# Mises à jour depuis un dépôt auto-hébergé

[English](UPDATES.en.md)

Par défaut, Toque cherche les nouvelles versions sur GitHub. Si le robot n'a pas d'accès direct à
Internet, un serveur HTTP(S) sur son réseau peut héberger les APK officielles et leurs métadonnées.
La recherche manuelle et les notifications utilisent la source sélectionnée.

## Sur le robot

Dans **Réglages › Mises à jour**, choisissez **Dépôt personnalisé**, saisissez l'adresse du
répertoire puis touchez **Appliquer** et **Rechercher une mise à jour**. Par exemple :

- `http://192.168.1.20:8080/updates/` (NAS ou serveur Docker)
- `http://homeassistant.local:8123/local/toque-updates/` (Home Assistant)

Le serveur doit répondre directement avec HTTP 200. En mode dépôt personnalisé, les redirections
sont refusées. En HTTPS, le certificat est vérifié (installez votre autorité locale sur le robot si
nécessaire). Toque ne contacte plus GitHub pour ses mises à jour tant que le dépôt est sélectionné.
Si le serveur est indisponible, la version installée continue de fonctionner. Pour revenir à la
source d'origine, choisissez **GitHub** puis **Appliquer**.

Utilisez un serveur que vous contrôlez et auquel vous faites confiance. La clé de signature de Toque
est publique : les signatures et empreintes fournies par le miroir ne prouvent pas à elles seules
l'origine officielle des fichiers. Préférez HTTPS sur un réseau où le trafic pourrait être modifié.
Les autres fonctions de Toque, dont la synchro Lidl, ont leurs propres connexions réseau.

## Format du dépôt

Un simple serveur web suffit. Publiez le fichier `release.json`, au format de l'API GitHub des
versions, à côté des APK d'origine. Par exemple :

```text
updates/
  release.json
  Toque-0.18.0.apk
  Toque-smart-0.18.0.apk
```

Toque choisit l'APK adaptée au robot et utilise le nom (`assets[].name`), la taille (`size`) et
l'empreinte facultative `digest` (`sha256:<64 caractères hexadécimaux>`). L'URL `browser_download_url`
de GitHub est ignorée en mode dépôt personnalisé. Si l'APK adaptée au robot est absente, aucune
installation n'est proposée.

Publiez les APK avant de remplacer `release.json` atomiquement, une fois tous les téléchargements
terminés. Gardez les anciennes APK pour les clients ayant déjà lu les métadonnées.

## Script de miroir

Le [script](../tools/update-mirror/mirror.py) fonctionne avec Python 3.9 ou plus sous Linux ou macOS,
sans dépendance externe. Depuis le dépôt :

```sh
python3 tools/update-mirror/mirror.py /chemin/vers/web/updates
```

Il récupère la dernière version stable officielle de GitHub, télécharge les APK Connect et Smart
présentes, vérifie leur taille et leur SHA-256 publié si disponible, puis publie les métadonnées en
dernier. Si GitHub ne fournit pas d'empreinte, le script calcule un SHA-256 pour le dépôt local.
Les APK déjà vérifiées sont réutilisées. Les anciennes versions restent disponibles et une erreur
laisse la version précédente accessible. Seul le serveur miroir a besoin d'un accès Internet.
Lancez le script via cron ou avec `--interval 21600` pour une mise à jour toutes les six heures.

### Docker Compose

Depuis `tools/update-mirror/` :

```sh
docker compose up -d
```

L'[exemple Compose](../tools/update-mirror/compose.yaml) lance le miroir Python toutes les six heures
et un serveur nginx au port 8080. Le répertoire partagé `updates/` reste sur l'hôte. Dans Toque,
saisissez `http://<hôte-docker>:8080/updates/`. Pour voir la première mise à jour :

```sh
docker compose logs mirror
```

### Home Assistant

Home Assistant [sert les fichiers statiques](https://www.home-assistant.io/integrations/http/#hosting-files)
de `/config/www/` sous `/local/`. Copiez `mirror.py` dans `/config/toque-mirror.py` et ajoutez dans
`configuration.yaml` cette [commande](https://www.home-assistant.io/integrations/shell_command/) :

```yaml
shell_command:
  toque_update_mirror: 'python3 /config/toque-mirror.py /config/www/toque-updates'
```

Rechargez les commandes shell ou redémarrez Home Assistant (redémarrage nécessaire si le répertoire
`www` vient d'être créé). Lancez une première fois `shell_command.toque_update_mirror` depuis Outils
de développement › Actions, puis programmez cette automatisation :

```yaml
alias: Miroir des mises à jour Toque
triggers:
  - trigger: time_pattern
    hours: "/6"
actions:
  - action: shell_command.toque_update_mirror
mode: single
```

Dans Toque, saisissez `http://<adresse-home-assistant>:8123/local/toque-updates/` (ou HTTPS). Les fichiers
sous `/local/` sont accessibles sans authentification à toute personne pouvant joindre cette adresse.
Home Assistant limite les commandes shell à 60 secondes. Si les téléchargements durent davantage,
lancez le script depuis un planificateur externe ou Docker et servez ses fichiers depuis le dossier `www`.

## Tests

```sh
python3 -m unittest discover -s tools/update-mirror -v
./gradlew :core:test --tests app.toque.core.UpdateTest
./gradlew :app:testDebugUnitTest --tests app.toque.UpdateRepositoryTest
```
