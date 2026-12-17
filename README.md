# Mint Brush Bridge

An Android app that reads an Oral-B iO6 toothbrush and passes it on to MemoMind glasses, so you
can see which part of your mouth to brush, the time and the pressure while you brush.

```
Oral-B iO6  ── Bluetooth ──▶  Mint Brush Bridge  ── Bluetooth ──▶  Mint Bristle Lens
                              on your phone                        on your glasses
```

<img src="docs/screenshot.png" width="280" alt="The app: one card for the brush with a Connect to brush button, one for the glasses, and a list of events">

> **Early version.** It works with a real iO6 and MemoMind One, but the connections still need more
> testing. See [What is not certain yet](#what-is-not-certain-yet).

## Install

**With [Obtainium](https://obtainium.imranr.dev/)**, which also keeps it up to date:

1. In Obtainium, choose **Add App**.
2. Paste `https://github.com/HelpGuedes/mint-brush-bridge` and press **Add**.

Or open this link on the phone:
[add to Obtainium](https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/HelpGuedes/mint-brush-bridge)

**By hand:** download the APK from the [latest release](https://github.com/HelpGuedes/mint-brush-bridge/releases/latest).

You need Android 8 or newer, MemoMind glasses paired with this phone, and the Mint Bristle Lens
plugin (version 0.2 or newer) on them. This app does not include that plugin.

## Use

1. Open **Mint Bristle Lens** in the MemoMind app, so the tooth chart shows on the glasses.
2. Close the Oral-B app. The brush accepts one connection at a time.
3. Open **Mint Brush Bridge**, press **Connect to brush**, allow *Nearby devices* and choose your glasses.
4. Wake the brush with its button, and brush.

The app keeps working with the screen off. Its notification has a **Stop** button.

### When something does not connect

| You see | Try |
| --- | --- |
| Looking for your brush | Wake the brush, bring it closer, and make sure the Oral-B app is closed |
| It keeps hanging up | If *Oral-B Toothbrush* is in the phone's Bluetooth settings, forget it there: the brush needs no pairing. Then press Connect |
| Glasses: App not open on the glasses | Open Mint Bristle Lens in the MemoMind app |
| Glasses: Ready | Nothing: it connects when you start brushing |
| Glasses: Connecting, and it stays that way | With the tooth chart on the glasses, swipe the MemoMind app away and wait 20 seconds |

**Copy events** copies what happened, step by step. Please include it in an
[issue](https://github.com/HelpGuedes/mint-brush-bridge/issues). Look through it first: it can contain
the name of your glasses.

## What is not certain yet

- **Sharing the glasses with the MemoMind app.** One way in can probably be shared, the other
  cannot. With the second, this app takes the connection only while you brush, and the glasses may
  then say that the MemoMind app is disconnected.
- **Pressure while brushing.** If the brush does not stay connected, its broadcasts still give the
  time, but the pressure only as OK or too hard.
- **Other iO brushes.** They should work the same way. Only the iO6 is described in the notes
  this app was built from.

## Privacy and safety

- No internet permission: nothing leaves the phone except to the brush and the glasses.
- It reads the brush. It writes only one thing, and only when you press *Save to brush* in Mint
  Bristle Lens: the time per quadrant, which it then reads back.

## Build

```sh
python build.py
```

That runs the tests and builds the APK with Android's own tools, without Gradle. You need Python 3.8,
a JDK 17 or newer, and the Android SDK; Android Studio brings the last two. Your build is signed with
a throwaway key, so it cannot update a version from here.

<details>
<summary>Making a release</summary>

```sh
python release.py 0.2.0
```

First describe the changes under `## 0.2.0` in `CHANGELOG.md`. The script sets the version, builds,
signs and puts the APK in `apk/`, tags and pushes. GitHub then publishes that APK, and Obtainium offers
the update. This works only on the PC with the signing key: Android refuses an update that was signed
with another one.
</details>

| File | What it does |
| --- | --- |
| `BrushReader.java` | Finds and follows the brush |
| `ConnectRules.java` | When to connect, and when to leave the brush alone |
| `BorrowRules.java` | When to hold the connection to the glasses |
| `BrushCodec.java` | The brush's bytes |
| `GlassesLink.java` | The connection to the glasses |
| `GlassesMessages.java` | MemoMind's message format |
| `BrushService.java` | Keeps it all running in the background |
| `MainActivity.java` | The screen |

## Credits and licence

[GPL-3.0](LICENSE). The brush protocol is ported from
[Bürstli](https://github.com/damnms/buerstli) (GPL-3.0), and the live values follow
[oralb-ha](https://github.com/thomasgregg/oralb-ha) (MIT). The messages to the glasses follow
MemoMind's [public developer documentation](https://github.com/memomind-open/plugin-open-platform).

This is an independent project. It is not made or endorsed by Oral-B, Procter & Gamble or MemoMind,
and it is not a medical device.
