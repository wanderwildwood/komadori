# Privacy

Last updated 29 December 2026.

komadori sends nothing anywhere. It cannot: it has no permission to use the internet.

That is the whole policy. The rest of this page is the evidence for it.

## What it asks for, and why

`app/src/main/AndroidManifest.xml` declares four permissions, and `INTERNET` is not among them.

- **Camera** (`CAMERA`): to take your pictures. The live picture is drawn on the screen and the
  frames you shoot are saved; nothing else is kept.
- **Microphone** (`RECORD_AUDIO`): to record a line of narration, when you ask for one in
  Review. Android asks you the first time. The microphone is open only while a line is being
  recorded, and the recording is a file in the film's own folder, like its frames.
- **Vibration** (`VIBRATE`): a short tick to confirm or to warn, so it can be felt without
  looking up from the puppet: a focus lock, the start and end of a focus pull, the exposure
  locked again, the level set, focus going soft, the camera knocked or lost.
- **Do Not Disturb** (`ACCESS_NOTIFICATION_POLICY`): for the Tools switch that keeps the phone
  quiet while you shoot. Nothing changes until you turn the switch on and allow it in Android's
  own list. komadori then adds one Do Not Disturb rule of its own, "Shooting in komadori",
  which follows your own rules for who may still reach you. It is on while komadori is in
  front and ends when you leave the app, or if the app crashes. If Android stops the app
  outright (a force stop, a flat battery), it ends the next time you open komadori. Your own
  Do Not Disturb and its schedules are never changed, and turning the switch off removes the
  rule.

## Where your films are

Every film and frame is saved in the app's own folder on this phone, with its sound, its
narration and the desktop recipe. Nothing goes into a cloud backup or a phone-to-phone
transfer.

A movie or GIF you export goes where you choose in Android's own picker, which can be a cloud
folder if you pick one, and it stays there after the app is removed. Share hands a movie, a GIF
or the recipe only to the app you choose.

Nothing is read from anywhere else except what you choose with Android's own picker: pictures
to import, a sound file, and reference pictures or a reference video. Each is copied into the
film's folder.

<!-- shared-about privacy section -->
## Who we are

komadori is made by wander wildwood, an independent developer: one person, not a company. wander wildwood is the data controller for anything the app itself handles, and that is very little. komadori keeps what you put in it on your phone and sends nothing to the developer, so the developer holds no data about you.

## How to contact us

Write to email@wanderthe.dev about your data, this policy or anything else. The same address is in the app, under About.

## Your rights

If you are in the EU, the EEA or the UK, the GDPR gives you the right to:

- see the personal data held about you (access)
- have it corrected (rectification) or deleted (erasure)
- limit how it is used (restriction)
- object to its use (objection)
- get a copy to take elsewhere (portability)
- withdraw your consent at any time, where something rests on it
- complain to a data protection supervisory authority, for example the one where you live

Similar laws elsewhere, such as the CCPA in California, give you the right to know, delete and correct, and to opt out of the sale or sharing of your data. Nothing from komadori is sold or shared.

Since komadori keeps what it stores only on your phone, you can exercise most of these rights yourself: delete any film in the app, clear the app's data in Android's settings, or uninstall the app, which deletes all of it. For anything you cannot do yourself, write to the address above.
<!-- /shared-about privacy section -->

<!-- shared-about legal section -->
## Legal basis (EU / EEA and UK)

The app gives the developer no personal data, so the developer needs no legal basis for it under the GDPR. What the app does on this phone, it does for you and for your own use.

## How long data is kept

What the app keeps on this phone stays until you delete it, clear the app's data in Android's settings or uninstall the app. Anything saved, shared or synced outside the app stays there until it is removed there.

## Dark mode

When Home, the author's launcher, is on the phone, the app follows its dark mode switch. It asks Home only whether dark mode is on, and the answer stays on the phone.
<!-- /shared-about legal section -->
