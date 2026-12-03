# Pochettes — clavier Android

Un clavier (AZERTY) qui propose des **pochettes d'album ou de single** d'après le texte tapé, et les envoie comme image.

## Comment ça marche
- Tu tapes un titre (« thriller », « fuck you lily allen »…), tu touches **Pochettes** : le clavier cherche chez **Deezer** et **Apple (iTunes)**, classe (titre exact, puis popularité Deezer) et affiche une rangée de pochettes.
- Un toucher sur une pochette l'envoie dans la conversation (`commitContent` : WhatsApp, Telegram, Signal, Messages, Messenger…). Si l'appli refuse les images d'un clavier, l'image est **copiée** : on la colle.
- Le texte n'est lu et envoyé **que panneau ouvert**, jamais dans un champ de mot de passe. Rien n'est enregistré.
- Appui long sur une lettre : accents (é è à ç…).

## Construire
- Rien à faire à la main : l'action GitHub « Clavier Pochettes » construit l'APK d'essai et le dépose dans une Release (`clavier-build<N>`).
- En local : `cd clavier && ./gradlew assembleDebug` (Android SDK nécessaire).

## Fichiers
- `CoverSearch.kt` : recherche Deezer + Apple, classement.
- `PochettesService.kt` : le clavier (touches, accents, panneau de pochettes, envoi de l'image).
- `SettingsActivity.kt` : écran d'accueil (activer, choisir, essayer, réglages, confidentialité).
