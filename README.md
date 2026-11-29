# Harmony

Harmony mimics the function of [Discord Drover](https://github.com/hdrover/discord-drover)'s "direct mode", but for android.

## What it does
- It runs a **local** VPN. Nothing goes to any VPN server.
- Only the **Discord app** goes through it, and only traffic to Discord's **voice servers** (`66.22.192.0/18` plus any it learns). Chat, images and every other app skip it.
- When Discord starts a voice call, its first packet is 74 bytes. Before sending it, the app sends `0x00`, then `0x01`, then waits 50 ms. Which is the same trick Drover uses.
- It watches Discord's DNS lookups. If Discord uses a voice server outside the known range, the app adds it automatically.

## installation
1. Go to releases
2. Find the latest version apk
3. Install the apk

No extra libraries. It's plain Java and Android, with minimum support for Android 8.0.

## How to use it
1. Open Harmony and tap the power button. Android asks once whether to allow the VPN, so tap OK.
2. Open Discord and join a voice channel. The log should say `trick applied`.
3. You'll see a key icon and a notification while it's on. That's normal.

**Auto start:** go to Settings → Network → VPN → Harmony → turn on **Always-on VPN**. Don't turn on "Block connections without VPN".

## If voice still doesn't connect
- Fully close Discord and open it again after pressing Start.
- Check the log for `New voice server ...` lines. Then leave the call and join again.
- If **Private DNS** is set to a custom hostname, the app can't see Discord's DNS. Set it to Automatic or Off.
- You can only run one VPN at a time on Android, if you have another one turn it off and try again.
- Optional: put a custom first packet in hex, like Drover's `drover-packet.bin`.


