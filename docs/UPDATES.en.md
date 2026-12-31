# Updates from a self-hosted repository

[Français](UPDATES.md)

By default, Toque checks GitHub for new versions. If the robot has no direct Internet access,
any HTTP(S) server on its network can host the official release metadata and APK files instead.
The normal update screen and automatic update notifications use the selected source.

## Set up the robot

In **Settings › Updates**, choose **Custom repository**, enter the base URL of the directory,
then tap **Apply** and **Check for an update**. For example:

- `http://192.168.1.20:8080/updates/` (NAS or Docker host)
- `http://homeassistant.local:8123/local/toque-updates/` (Home Assistant)

The server should return the files directly with HTTP 200. Redirects are rejected in custom
repository mode. HTTPS uses certificate validation (install your home CA on the robot if needed).
Toque does not contact GitHub for updates while the custom repository is selected. If the server
is unavailable, the installed app continues to work. Select **GitHub** and **Apply** at any time
to return to the default source.

Use a server you control and trust. The project's APK signing key is public, so signature checks
and checksums supplied by a mirror cannot independently establish that its contents are official.
Prefer HTTPS on networks where other devices can modify traffic. Other Toque features, such as
Lidl recipe sync, have their own network connections.

## Repository format

A static web server is sufficient. Publish the release's GitHub-style `release.json` next to
its original APKs. With version `0.18.0`, for example:

```text
updates/
  release.json
  Toque-0.18.0.apk
  Toque-smart-0.18.0.apk
```

Metadata uses the usual GitHub latest-release JSON format (`tag_name`, `name`, `body`, `assets`).
The updater selects the APK for the robot, and uses `assets[].name`, `size` and the optional
`digest` (`sha256:<64 hexadecimal characters>`). The GitHub `browser_download_url` is ignored in
custom repository mode. If an APK for your robot is missing, no installation is offered.

Publish the APKs first and replace `release.json` atomically only when every advertised APK is
complete. Keep the previously published APK files available for clients that already fetched their
metadata.

## Reference mirror script

The [mirror script](../tools/update-mirror/mirror.py) needs Python 3.9 or later on Linux or macOS
and uses only the standard library. Run it from the repository root:

```sh
python3 tools/update-mirror/mirror.py /path/to/web/updates
```

It fetches the latest official stable GitHub release, downloads the Connect and Smart APKs when
present, validates their size and published SHA-256 digest when available, and publishes the metadata
last. When GitHub omits a digest, the script adds a locally calculated SHA-256 to the mirror metadata.
Existing verified APKs are reused. It keeps older releases so ongoing downloads can finish, and a
failed refresh leaves the previous release available. Requests to GitHub need Internet access only
from the mirror host. Schedule the command with cron, or add `--interval 21600` for a six-hour loop.

### Docker Compose

From `tools/update-mirror/`:

```sh
docker compose up -d
```

The [Compose example](../tools/update-mirror/compose.yaml) starts a Python mirror that refreshes
every six hours and an nginx web server on port 8080. The shared `updates/` directory persists across
container restarts. On Toque, use `http://<docker-host>:8080/updates/`. To check the first refresh:

```sh
docker compose logs mirror
```

### Home Assistant

Home Assistant can [serve static files](https://www.home-assistant.io/integrations/http/#hosting-files)
from `/config/www/` at `/local/`. Copy `mirror.py` to `/config/toque-mirror.py` and configure this
[shell command](https://www.home-assistant.io/integrations/shell_command/) in `configuration.yaml`:

```yaml
shell_command:
  toque_update_mirror: 'python3 /config/toque-mirror.py /config/www/toque-updates'
```

Reload shell commands or restart Home Assistant. If the `www` directory is new, restart Home Assistant
after creating it. Run `shell_command.toque_update_mirror` once from Developer Tools › Actions to
publish the initial release. To refresh automatically, add an automation:

```yaml
alias: Refresh Toque update mirror
triggers:
  - trigger: time_pattern
    hours: "/6"
actions:
  - action: shell_command.toque_update_mirror
mode: single
```

Point Toque to `http://<home-assistant-address>:8123/local/toque-updates/` (or its HTTPS equivalent).
The `/local/` files are publicly accessible to anyone who can reach that Home Assistant address.
Home Assistant limits shell commands to 60 seconds. If downloads take longer, run the script from a
separate scheduler or the Docker example and serve its output from the Home Assistant `www` directory.

## Tests

```sh
python3 -m unittest discover -s tools/update-mirror -v
./gradlew :core:test --tests app.toque.core.UpdateTest
./gradlew :app:testDebugUnitTest --tests app.toque.UpdateRepositoryTest
```
