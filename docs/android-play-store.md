# Tool Proj sur Android et le Play Store

L'app Android est une **Trusted Web Activity** : c'est l'app web (https://toolproj.panamedev.fr/) affichée plein écran par Chrome, avec son icône, son écran de lancement, les notifications et les liens qui s'ouvrent dans l'app. Elle se met à jour toute seule avec le site : **on ne republie sur le Play Store que si le paquet Android change.**

- Nom : **Tool Proj** — identifiant du paquet : `fr.panamedev.toolproj`
- Le projet est dans `android/`, la construction automatique dans `.github/workflows/android.yml` (GitHub → onglet **Actions** → « App Android » → **Run workflow**).
- Le résultat arrive dans l'onglet **Releases** du dépôt : un `.apk` à installer sur le téléphone, et (une fois la clé de signature ajoutée) un `.aab` pour le Play Store.

## Étape 1 — essayer sur ton téléphone

1. GitHub → **Releases** → la plus récente (« App Android … ») → télécharge le fichier `….apk` (connecté à ton compte GitHub).
2. Ouvre-le : Android demande d'autoriser l'installation depuis le navigateur, accepte.
3. Tool Proj s'ouvre. Tant que la clé de signature n'est pas ajoutée (étape 2), une fine barre d'adresse peut apparaître en haut : c'est normal.
4. Pour réinstaller une nouvelle version d'essai, **désinstalle l'ancienne d'abord**.

## Étape 2 — ajouter la clé de signature (une seule fois)

Le Play Store veut un paquet signé avec une « clé d'envoi ». Elle est dans le dossier que je t'ai envoyé (`upload.jks.base64.txt` et `secrets-github.txt`). **Garde ces fichiers en lieu sûr (gestionnaire de mots de passe) : si tu perds la clé, il faut demander un changement de clé à Google.**

GitHub → ton dépôt **Tool-Proj** → **Settings** → **Secrets and variables** → **Actions** → **New repository secret**, quatre fois :

| Nom | Valeur |
|---|---|
| `ANDROID_KEYSTORE_BASE64` | tout le contenu de `upload.jks.base64.txt` |
| `ANDROID_KEYSTORE_PASSWORD` | le mot de passe écrit dans `secrets-github.txt` |
| `ANDROID_KEY_ALIAS` | `toolproj` |
| `ANDROID_KEY_PASSWORD` | le même mot de passe |

Ensuite : **Actions → App Android → Run workflow**. La Release contient maintenant `ToolProj-….aab` (pour le Play Store) et `ToolProj-….apk` (signé).

## Étape 3 — le compte Play Console

1. Crée un compte développeur : https://play.google.com/console (25 $ une seule fois, vérification d'identité de Google, parfois quelques jours).
2. **Créer l'application** : nom « Tool Proj », langue français, **application** (pas jeu), **gratuite**.
3. **Tests → Test interne** (ou fermé) → **Créer une version** → envoie le `.aab`. Laisse **Google gérer la signature** (« Play App Signing »).
4. **Configuration → Intégrité de l'application → Signature de l'application** : copie l'**empreinte SHA-256 du certificat de signature de l'application** et **donne-la-moi** : je l'ajoute dans `https://toolproj.panamedev.fr/.well-known/assetlinks.json`. C'est ce qui fait disparaître la barre d'adresse (sans ça, l'app marche mais avec la barre).

## Étape 4 — la fiche du Play Store

Les textes sont prêts dans `android/store/fiche-play-store.md`. À remplir dans Play Console :

- **Politique de confidentialité** : https://toolproj.panamedev.fr/confidentialite.html
- **Sécurité des données** : voir `android/store/fiche-play-store.md` (e-mail, contenu créé, données chiffrées en transit, suppression sur demande).
- **Classification du contenu** : questionnaire, réponses « non » partout (aucune violence, etc.).
- **Public cible** : 18 ans et plus (outil de travail).
- **Pubs** : aucune. **Application gouvernementale / santé / finance** : non.
- **Icône 512 × 512** : `public/icons/icon-512.png`. **Image de présentation 1024 × 500** et **captures d'écran** : dans `android/store/`.

## Étape 5 — publier

- Pour un compte personnel créé récemment, Google impose d'abord un **test fermé avec au moins 12 testeurs pendant 14 jours** avant de pouvoir publier pour tout le monde. Invite 12 personnes (adresses Gmail) dans le test fermé.
- Ensuite : **Production → Créer une version → Envoyer pour examen**. L'examen prend de quelques heures à quelques jours.

## Mettre à jour plus tard

- Un changement de l'app web (écrans, fonctions) : **rien à faire**, l'app Android l'affiche tout de suite.
- Un changement du paquet Android (icône, nom, couleurs, autorisations) : change `android/`, lance « App Android », envoie le nouvel `.aab` dans Play Console. Le numéro de version Android augmente tout seul (numéro de la construction).
