# Privacy

Stop Motion sends nothing anywhere. It cannot: it has no permission to use the internet.

That is the whole policy. The rest of this page is the evidence for it.

## What it asks for, and why

`app/src/main/AndroidManifest.xml` declares two permissions, and `INTERNET` is not among them.

- **Camera** (`CAMERA`): to take your pictures. The live picture is drawn on the screen and the
  frames you shoot are saved; nothing else is kept.
- **Vibration** (`VIBRATE`): one short tick that confirms a focus lock, so it can be felt
  without looking up from the puppet.

## Where your sequences are

Every sequence, frame and export is saved in the app's own folder on this phone. Nothing goes into
a cloud backup or a phone-to-phone transfer, and nothing is read from anywhere else except the
pictures you choose to import with Android's own picker.

<!-- shared-about privacy section -->
## Who we are

Stop Motion is made by wander wildwood, an independent developer: one person, not a company. wander wildwood is the data controller for anything the app itself handles, and that is very little. Stop Motion keeps what you put in it on your phone and sends nothing to the developer, so the developer holds no data about you.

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

Similar laws elsewhere, such as the CCPA in California, give you the right to know, delete and correct, and to opt out of the sale or sharing of your data. Nothing from Stop Motion is sold or shared.

Since Stop Motion keeps what it stores only on your phone, you can exercise most of these rights yourself: delete any sequence in the app, clear the app's data in Android's settings, or uninstall the app, which deletes all of it. For anything you cannot do yourself, write to the address above.
<!-- /shared-about privacy section -->
