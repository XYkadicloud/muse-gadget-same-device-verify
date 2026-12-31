"""Same-device pairing bridge for the verification app.

All pairing logic (P-256 ECDH, AES-GCM records, BLE framing, provisioning)
comes from the upstream Python SDK in ``vendor/muse-gadget-sdk/linux/src``
(``musegadget``). This module only configures the Android state directory and
adapts Chaquopy's Java/Python boundary, the same way muse-gadget-everywhere
does.
"""

from __future__ import annotations

import logging
import os
import threading
import time


def configure(files_dir: str) -> None:
    state = os.path.join(files_dir, "musegadget")
    os.environ["MUSEGADGET_STATE_DIR"] = state
    os.makedirs(state, mode=0o700, exist_ok=True)

    # Chaquopy loads its CA list from the APK; upstream tls.py checks SSL_CERT_FILE.
    bundle = os.path.join(files_dir, "chaquopy", "cacert.pem")
    if os.path.isfile(bundle):
        os.environ["SSL_CERT_FILE"] = bundle

    if not logging.getLogger().handlers:
        logging.basicConfig(
            level=logging.INFO,
            format="%(asctime)s %(levelname)s %(name)s: %(message)s",
        )

    from musegadget import config
    from pathlib import Path

    # The SDK compares state_dir() with its Debian default (/var/lib/musegadget)
    # and treats a mismatch as unreadable; point it at a path under our app dir.
    config.DEFAULT_STATE_DIR = Path(files_dir, "musegadget-default")


def get_ble_name(files_dir: str) -> str:
    configure(files_dir)
    from musegadget import identity

    return identity.load_or_create().ble_name


def save_sdk_token(files_dir: str, token: str) -> None:
    configure(files_dir)
    from musegadget import config

    token = token.strip()
    if not token:
        raise ValueError("empty SDK token")
    if not config._SDK_TOKEN.fullmatch(token):
        raise ValueError(
            f"SDK token has wrong shape ({len(token)} chars); copy it again from gadgets.muse.ai"
        )
    path = config.state_dir() / config.SDK_TOKEN_FILE
    config.state_dir().mkdir(mode=0o700, parents=True, exist_ok=True)
    import tempfile

    fd, temporary = tempfile.mkstemp(prefix=".sdk-token-", dir=path.parent)
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as output:
            output.write(token)
            output.flush()
            os.fsync(output.fileno())
        os.replace(temporary, path)
    finally:
        if os.path.exists(temporary):
            os.unlink(temporary)


def get_sdk_token(files_dir: str) -> str | None:
    configure(files_dir)
    from musegadget import config

    try:
        return config.sdk_token()
    except ValueError:
        return None


def is_paired(files_dir: str) -> bool:
    configure(files_dir)
    from musegadget import config

    return config.load_json(config.PAIRING_FILE) is not None


def pairing_summary(files_dir: str) -> str:
    """Short human-readable summary of the saved pairing, for the UI."""
    configure(files_dir)
    from musegadget import config, identity

    saved = config.load_json(config.PAIRING_FILE)
    if not saved:
        return "未配对 (not paired)"
    ident = identity.load_or_create()
    user = saved.get("username") or "?"
    node = saved.get("node_id") or ident.node_id
    return f"已配对 (paired): node_id={node}, user={user}"


class _TransportAdapter:
    """Bridge Chaquopy's list/jarray conversion gap for the upstream transport protocol."""

    def __init__(self, native) -> None:
        self._native = native

    def send_packets(self, packets) -> None:
        from musegadget.ble_framing import CHUNK_STAGGER_S

        log = logging.getLogger("verify.sdk_bridge")
        packets = list(packets)
        for i, packet in enumerate(packets):
            if i:
                time.sleep(CHUNK_STAGGER_S)
            if not self._native.send_packet(bytes(packet)):
                log.warning("setup reply packet %d/%d dropped", i + 1, len(packets))

    def mtu(self) -> int:
        return int(self._native.mtu())

    def attach_controller(self, controller) -> None:
        class _BytesBoundary:
            def on_write(self, value) -> None:
                controller.on_write(bytes(value))

            def __getattr__(self, name):
                return getattr(controller, name)

        self._native.attach_controller(_BytesBoundary())

    def disconnect(self, delay: float = 0.0) -> None:
        self._native.disconnect(float(delay))

    def shutdown(self) -> None:
        self._native.shutdown()


def run_pairing(transport, files_dir: str, sdk_token: str = "", timeout_s: int = 600) -> bool:
    """Open BLE setup until the Muse app pairs this phone or the window closes."""
    configure(files_dir)
    from musegadget import __version__, identity
    from musegadget.ble_setup import SetupController
    from musegadget.pair import FIRST_PROBE_WAIT_S, _SystemNetwork, _verify_and_save
    from musegadget.pairing import PairingSession

    log = logging.getLogger("verify.sdk_bridge")
    token = sdk_token or None
    ident = identity.load_or_create()
    pairing = PairingSession(
        node_id=ident.setup_node_id,
        device_id=ident.device_id,
        mac=ident.mac,
        firmware_version=__version__,
        sdk_token=token,
    )
    completed = threading.Event()
    system_network = _SystemNetwork()
    native = transport
    transport = _TransportAdapter(transport)
    controller = SetupController(
        pairing=pairing,
        identity=ident,
        version=__version__,
        transport=transport,
        network=system_network,
        provision=lambda credentials, commit: _verify_and_save(
            credentials, commit, ident.setup_node_id, token
        ),
        on_complete=completed.set,
    )
    window = threading.Timer(timeout_s, transport.shutdown)
    window.daemon = True
    try:
        system_network.start(FIRST_PROBE_WAIT_S)
        transport.attach_controller(controller)
        log.info("setup open for %ds as %s", timeout_s, ident.ble_name)
        controller.start()
        window.start()
        deadline = time.monotonic() + timeout_s
        while not completed.wait(0.2):
            if not native.is_open() or time.monotonic() >= deadline:
                break
    finally:
        window.cancel()
        if completed.is_set():
            # Give the phone time to read the final auth_ok notification.
            time.sleep(1.5)
        controller.stop()
        system_network.stop()
    return completed.is_set()
