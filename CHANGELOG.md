# Changelog

## 0.1.2

- Works with a real iO6 and real glasses: starts by itself, counts along and shows too much pressure
- Uses the connection to the glasses only while you brush. Before, it held it all the time, which
  could show "App disconnected" and keep the MemoMind app from closing the plugin
- First tries a way in that can be shared with the MemoMind app
- Events show how long each connection to the glasses lasted and why it ended

## 0.1.1

- No more endless connecting and disconnecting: after three failed tries the app reads the brush's
  broadcasts, which still give the time and too much pressure. Connect tries again
- Says so when the brush is paired with the phone, which it does not need and can cause this
- Events show why and when the brush hung up, and what it broadcasts

## 0.1.0

First release. Not yet tried with a real brush and real glasses.

- Finds an Oral-B iO and follows it: time, pressure, mode and battery
- Connects to the brush, or reads its broadcasts when it does not stay connected
- Passes everything on to Mint Bristle Lens on MemoMind glasses
- Keeps running with the screen off
- Saves the time per quadrant to the brush, when asked in Mint Bristle Lens
