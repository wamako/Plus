# Reconnect Android to Codex Cloud through Termux

This worked on ARM64 Android with Codex CLI 0.180.0. No computer is required.

1. Ask Codex to verify the current Cloud SSH portal, canonical environment ID, SSH username and ED25519 fingerprint. Use the fresh values each time.
2. Enable Android Wireless debugging on trusted Wi-Fi. In Termux run `adb devices`. If disconnected, use `adb connect 127.0.0.1:PORT` with the current main Wireless debugging port. If pairing is needed, use `adb pair 127.0.0.1:PAIR_PORT` with the separate pairing dialog port first. Enter the code privately. Confirm the phone shows as `device`.
3. If signed out, run `proot -b "$PREFIX/etc/resolv.conf:/etc/resolv.conf" codex login --device-auth`. Keep codes private.
4. Replace USER and ENV_ID below. Accept only the verified SSH fingerprint. This grants the cloud workspace access to the Termux ADB server and all its authorized devices while connected.

```sh
ssh -N -o ExitOnForwardFailure=yes -o ServerAliveInterval=30 \
  -o "ProxyCommand=proot -b $PREFIX/etc/resolv.conf:/etc/resolv.conf codex tcp-tunnel --environment-id %n" \
  -R 127.0.0.1:15037:127.0.0.1:5037 USER@ENV_ID
```

5. Leave Termux running. Ask Codex to verify with `adb -H 127.0.0.1 -P 15037 devices -l` and select the verified phone with `-s SERIAL`.
6. Press Ctrl+C in Termux and disable Wireless debugging when finished.

## Fresh Termux setup on ARM64 only

```sh
pkg update && pkg upgrade
pkg install android-tools openssh openssl nodejs-lts proot ca-certificates
npm install -g @openai/codex --os=linux --cpu=arm64 --include=optional
codex --version
codex tcp-tunnel --help
```
