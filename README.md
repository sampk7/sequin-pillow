# Sequin Pillow

A full-screen, two-colour flip-sequin pillow for Android.
Swipe right: gold turns white. Swipe left: white turns back to gold.
Up, down, and diagonal swipes ruffle the sequins and each direction vibrates differently.
No sound, no menus, no internet.

## How the build works
Every push to `main` makes GitHub build the app (Actions tab, about 3–5 minutes).
When it finishes, open the run and download:
- **SequinPillow-APK**: install this on your phone to try it.
- **SequinPillow-AAB**: upload this to Google Play.

## One-time setup: signing secrets
Google Play only accepts apps signed with *your* key.
In this repository go to **Settings → Secrets and variables → Actions → New repository secret** and add:

| Name | Value |
|---|---|
| `KEYSTORE_BASE64` | entire contents of `KEYSTORE_BASE64.txt` |
| `KEYSTORE_PASSWORD` | contents of `KEYSTORE_PASSWORD.txt` |

Keep `sequin-pillow-upload-key.jks` and its password backed up somewhere safe (not in this repo).
You need the same key for every future update.

## Tweaks
- Sequin size: `SEQUIN_MM` in `PillowView.java` (5 mm by default, the real size of mermaid-pillow sequins).
- Finger width: `FINGER_RADIUS_MM` in the same file.
- Look and shine: `app/src/main/assets/sequins.frag`.
- Vibration feel: `Haptics.java`.

Play Store listing images are in `store/`.
