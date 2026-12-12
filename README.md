# Archipelobby

A Spring Boot web application for managing Archipelago multiworld YAML files with Discord authentication. Users can
create rooms organized by Discord guilds, upload YAML files for Archipelago games, generate multiworlds directly from
uploaded YAMLs, and easily download individual or bundled entries.

## Features

- **Discord OAuth2 Authentication**: Secure login using Discord accounts
- **Discord Bot Integration**: Retrieve user guild memberships and permissions
- **Room Management**: Create and organize rooms by Discord guild
- **YAML File Uploads**: Upload and manage Archipelago YAML configuration files
- **Entry Management**: Add, rename, download, and delete entries within rooms
- **APWorld Support**: Upload custom `.apworld` game files so their YAMLs can be accepted and generated
- **Multiworld Generation**: Generate an Archipelago multiworld from a room's YAMLs and APWorlds, producing patch
  files, a generated game bundle, and an optional walkthrough
- **Bulk Download**: Download all YAML files in a room as a ZIP archive
- **Role-Based Access**: Guild administrators have additional permissions for room and entry management
- **Reactive Architecture**: Built with Spring WebFlux for non-blocking, reactive operations
- **R2DBC Database**: Uses reactive database access with H2, versioned via Flyway migrations

## Technology Stack

- **Language**: Kotlin 2.4.21
- **Framework**: Spring Boot 4.1.2
- **Architecture**: Spring WebFlux (Reactive)
- **Database**: H2 with R2DBC, schema managed by Flyway
- **Authentication**: Spring Security with OAuth2 (Discord)
- **Discord Integration**: Discord4J 3.3.3
- **Template Engine**: Thymeleaf
- **Build Tool**: Gradle (Kotlin DSL)
- **Java Version**: 25
- **Multiworld Generation**: Archipelago (bundled as a git submodule), invoked via Python subprocess

## Architecture

Most external dependencies (Discord, file storage, Archipelago generation) are hidden behind an interface with two
implementations, selected by Spring profile:

| Interface                     | Production impl                                                                          | Dev/test impl                                                                                    |
|-------------------------------|------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------------|
| `DiscordService`              | `RealDiscordService` (`discord` profile)                                                 | `DevDiscordService` (`!discord` profile, configured via `archipelobby.discord.dev.*` properties) |
| `UploadsService`              | `FileSystemUploadsService`                                                               | `InMemoryUploadsService`                                                                         |
| `ArchipelagoGeneratorService` | `RealArchipelagoGeneratorService` (shells out to the `Archipelago` submodule via Python) | test doubles in `src/test`                                                                       |

The `prod` profile activates the `discord` profile group (see `application.properties`), which wires up the real
Discord OAuth2/bot integration; the default `dev` profile uses the in-memory/simulated implementations so the app
runs locally with no external credentials. **When changing one of these interfaces, update every implementation**,
not just the one you're testing against.

## Prerequisites

- Java 25 or higher
- Python 3 (3.11–3.13) with `pip` available on `PATH` — used to run Archipelago's generation scripts
- Git (with submodule support, for the bundled `Archipelago` checkout)
- Discord application with OAuth2 credentials
- Discord bot token (for guild membership verification)

## Getting the Code

This project embeds [Archipelago](https://github.com/ArchipelagoMW/Archipelago) as a git submodule, which is required
to generate multiworlds. Clone with submodules included:

```bash
git clone --recurse-submodules <repo-url>
```

If you already cloned without `--recurse-submodules`, fetch it afterward:

```bash
git submodule update --init --recursive
```

## Configuration

The application requires the following environment variables:

### Required Environment Variables

```bash
# Discord OAuth2 credentials (for user login)
DISCORD_CLIENT_ID=your_discord_client_id
DISCORD_CLIENT_SECRET=your_discord_client_secret

# Discord bot token (for guild membership/admin checks)
DISCORD_BOT_TOKEN=your_discord_bot_token
# Public application origin used in bot-generated login links
ARCHIPELOBBY_BASE_URL=https://lobby.example.com
# Optional: Data directory for uploads and database
DATA_DIR=/path/to/data  # Defaults to ./data
```

### Setting up Discord Application

1. Go to [Discord Developer Portal](https://discord.com/developers/applications)
2. Create a new application
3. Navigate to OAuth2 settings and add redirect URI: `http://localhost:8080/login/oauth2/code/discord`
4. Copy the Client ID and Client Secret
5. Navigate to Bot settings and create a bot
6. Copy the Bot Token
7. Enable necessary bot permissions and invite the bot to your Discord server
8. Set `ARCHIPELOBBY_BASE_URL` to the public origin of this application. The bot automatically registers a global
   `/login` command; Discord may take up to one hour to make a new global command visible. Users can also DM `/login`
   to the bot without waiting for the command to appear.

## Running the Application

### Using Gradle

```bash
# Set environment variables
export DISCORD_CLIENT_ID=your_client_id
export DISCORD_CLIENT_SECRET=your_client_secret
export DISCORD_BOT_TOKEN=your_bot_token
export ARCHIPELOBBY_BASE_URL=http://localhost:8080

# Run the application
./gradlew bootRun
```

By default, the app runs with the `dev` profile active, which uses an in-memory H2 database and a simulated Discord
service (see `application-dev.properties`) so it can be run locally without real Discord credentials.

### Using Docker

```bash
# Build the Docker image
docker build -t archipelobby .

# Run the container
docker run -p 8080:8080 \
  -e DISCORD_CLIENT_ID=your_client_id \
  -e DISCORD_CLIENT_SECRET=your_client_secret \
  -e DISCORD_BOT_TOKEN=your_bot_token \
  -e ARCHIPELOBBY_BASE_URL=https://lobby.example.test \
  -e ARCHIPELOBBY_MULTISERVER_PUBLIC_DOMAIN=example.test \
  -e ARCHIPELOBBY_MULTISERVER_LOBBY_HOST=lobby.example.test \
  -v /path/to/data:/data \
  archipelobby
```

The application generates its internal MultiServer token on startup. Set
`ARCHIPELOBBY_MULTISERVER_TOKEN` explicitly only when running multiple
application replicas or when MultiServer wrapper processes can survive an
application restart.

The application will be available at `http://localhost:8080`. MultiServer child
listeners use an internal port range and bind to loopback; do not publish that
range in Docker, a Kubernetes Service, a firewall, or a load balancer.

### k3s and Cloudflare Tunnel hostname routing

Each running room is addressed by its stable public UUID in a hostname, for
example `wss://room-550e8400-e29b-41d4-a716-446655440000.example.test:443/`.
The room page advertises only this root-path WebSocket URL after the child
listener is ready. The explicit `:443` is intentional: the pinned Archipelago
client falls back to port `38281` when a WebSocket URL omits its port.

Configure one wildcard DNS record for `*.example.test` to the Cloudflare Tunnel.
Route both the lobby hostname and wildcard room hostnames to the same
Archipelobby Kubernetes Service on its HTTP port. For a locally-managed Tunnel,
put the exact lobby rule before the wildcard and finish with a catch-all:

```yaml
ingress:
  - hostname: lobby.example.test
    service: http://archipelobby:8080
  - hostname: "*.example.test"
    service: http://archipelobby:8080
  - service: http_status:404
```

The Kubernetes Service needs to expose only port `8080` (targeting the app's
HTTP listener). Do not create per-room DNS records, Tunnel rules, certificates,
or public child-server ports. `cloudflared` terminates client TLS and forwards
HTTP/WebSocket traffic to the app; the app selects a room by validating the
incoming Host against `ARCHIPELOBBY_MULTISERVER_PUBLIC_DOMAIN` and the room UUID.
Do not set Tunnel `httpHostHeader` to a shared origin name; verify that the
public Host reaches the application unchanged. The production profile does not
trust forwarded-host headers.

Set `ARCHIPELOBBY_MULTISERVER_PUBLIC_DOMAIN`,
`ARCHIPELOBBY_MULTISERVER_LOBBY_HOST`, and the HTTPS `ARCHIPELOBBY_BASE_URL` to
your deployment's public values. Management and lobby requests belong on the
configured lobby host; gameplay WebSockets are accepted only at `/` on a valid
room hostname. Unknown room hosts and non-root gameplay paths are rejected.

After deployment, verify the Host received by the application, wildcard DNS and
edge TLS, and an actual WebSocket connection through the Tunnel. Tunnel ingress
validation alone does not prove public DNS, TLS, Host preservation, or
end-to-end game-client compatibility. Keep the application and its child
MultiServer processes in the same pod so the app can proxy to the private
loopback listeners.

The Docker build installs Archipelago's pinned Python dependencies into the
image. This avoids an interactive dependency prompt when opening a room.

## Usage

1. **Login**: Navigate to the application and login with Discord OAuth, or request a private login link by running
   `/login` in a server shared with the bot or by DMing `/login` to the bot. Open the one-time link within five minutes
2. **Create Room**: Select a Discord guild you administer and create a new room
3. **Upload YAML**: In a room, upload Archipelago YAML files with entry names. World-generation warnings emitted while validating a YAML do not prevent its upload.
4. **Upload APWorlds**: Upload any custom `.apworld` files needed by the room's games
5. **Manage Entries**: Rename, download, or delete individual entries
6. **Generate**: Generate a multiworld from the room's YAMLs, producing patch files, a generated game bundle, and a
   walkthrough
7. **Download All**: Download all YAML files in a room as a ZIP archive
8. **Room Administration**: Guild admins can delete rooms and manage all entries and APWorlds

The room tracker reads player progress from the latest successful save while the
MultiServer is running. Autosave runs every 60 seconds, so displayed progress may
lag gameplay by about a minute. Stopped rooms show a tracker-unavailable message.

MultiServer saves are uncompressed UTF-8 JSON stored in `APSAVES`, with a versioned
envelope containing the complete resumable Python state and a tracker projection.
The Kotlin tracker reads that projection directly from the database. Initial
startup persists a zero-progress save; autosave and shutdown update it. Generated
`.archipelago` multidata keeps Archipelago's native format.

JSON saves replace the pre-release pickle format without migration or fallback.
Discard existing development saves before switching formats, and restart running
MultiServers when deploying the wrapper and Kotlin changes together.

## Development

### Building the Project

```bash
# Build JAR
./gradlew bootJar

# Run all tests
python3 -m pip install -r python/test-requirements.txt
./gradlew test

# Run a single test class
./gradlew test --tests "com.github.derminator.archipelobby.ZipUtilsTest"
```

Running the app or its tests locally requires `python3` (3.11–3.13) with `pip` available on `PATH`; the app spawns
CPython as a subprocess to run Archipelago's generation scripts. Tests live under `src/test/kotlin`, mirroring the
package layout of `src/main/kotlin`.

### Notes for Contributors (Human or AI)

- The `dev` profile (default) must keep working without real Discord credentials or network access — don't add code
  paths that assume `RealDiscordService`/`RealArchipelagoGeneratorService` are always present.
- Database schema changes go in a new Flyway migration under `src/main/resources/db/migration`, named
  `V{next-number}__Description.sql` (or `.kt` for a Java/Kotlin-based migration, see `V9__BackfillLocationCounts.kt`).
  Never edit an already-applied migration; add a new one instead.
- Reactive/coroutine code mixes Kotlin coroutines with Project Reactor via `mono { }` builders and
  `kotlinx-coroutines-reactor`; keep controller/service methods suspending or `Mono`/`Flux`-returning rather than
  blocking.
- Server-rendered pages are Thymeleaf templates in `src/main/resources/templates`, with static assets (CSS/JS) in
  `src/main/resources/static`.
- Run `./gradlew test` before committing; CI (`.github/workflows/test.yml`) runs the same command on JDK 25 /
  Python 3.13.

### Project Structure

```
src/main/kotlin/
├── ArchipelobbyApplication.kt        # Main application entry point
├── SecurityConfiguration.kt          # Security and OAuth2 configuration
├── WebFluxConfiguration.kt           # WebFlux configuration
├── WebSessionConfiguration.kt        # Reactive session configuration
├── GlobalExceptionHandler.kt         # Global exception handling
├── PatchFiles.kt                     # Patch file helpers
├── ZipUtils.kt                       # ZIP bundling helpers
├── controllers/
│   ├── IndexController.kt            # Home page controller
│   └── RoomController.kt             # Room, entry, APWorld, and generation management
├── data/
│   ├── Room.kt                       # Data models and repositories
│   ├── RoomService.kt                # Business logic for rooms/entries
│   ├── EntryYaml.kt                  # YAML entry parsing
│   └── Puns.kt                       # Room naming helpers
├── discord/
│   ├── DiscordBotConfiguration.kt    # Discord bot client setup
│   ├── DiscordOAuth2UserService.kt   # Custom OAuth2 user service
│   ├── DiscordService.kt             # Discord service abstraction
│   ├── RealDiscordService.kt         # Production Discord service
│   ├── DevDiscordConfiguration.kt    # Simulated Discord config for local dev
│   └── DevDiscordService.kt          # Simulated Discord service for local dev
├── generator/
│   ├── ArchipelagoGeneratorService.kt      # Multiworld generation abstraction
│   ├── RealArchipelagoGeneratorService.kt  # Generation via Archipelago's Generate.py
│   ├── GameCatalogService.kt               # Lists generatable games (core + APWorlds)
│   └── PythonScriptRunner.kt                # Runs Archipelago's Python scripts as subprocesses
├── security/
│   ├── DiscordPrincipal.kt           # Discord-backed authentication principal
│   └── DiscordPrincipalConverter.kt  # Converts OAuth2 tokens to DiscordPrincipal
└── storage/
    ├── UploadsService.kt             # File storage abstraction
    ├── FileSystemUploadsService.kt   # Production file-based storage
    └── InMemoryUploadsService.kt     # In-memory storage for dev/tests
```

## Database

The application uses an embedded H2 database with R2DBC. The schema is versioned with Flyway migrations under
`src/main/resources/db/migration` and includes:

- `ROOMS`: Stores room information (guild ID, name, generated game/walkthrough file paths)
- `ENTRIES`: Stores YAML file entries (room ID, user ID, name, game, file path, location count)
- `ENTRY_PATCH_FILES`: Stores generated patch files associated with an entry
- `APWORLDS`: Stores uploaded `.apworld` files (room ID, user ID, file name/path, game name)
- `APSAVES`: Stores each room's versioned JSON save and tracker projection as UTF-8 bytes

In production mode, the database is persisted to the configured data directory.

## Profiles

- **dev** (default): Uses an in-memory H2 database and a simulated Discord service, for local development without
  real Discord credentials
- **prod**: Uses a file-based H2 database at `${DATA_DIR}/db` and the real Discord OAuth2/bot integration

To run in production mode:

```bash
./gradlew bootRun --args='--spring.profiles.active=prod'
```

## API Endpoints

- `GET /` - Home page
- `GET /rooms` - List all rooms
- `POST /rooms` - Create a new room
- `GET /rooms/{roomId}` - View room details, entries, and APWorlds
- `POST /rooms/{roomId}/entries` - Upload a new YAML entry
- `POST /rooms/{roomId}/entries/{entryId}/rename` - Rename an entry
- `POST /rooms/{roomId}/entries/{entryId}/delete` - Delete an entry
- `GET /rooms/{roomId}/entries/{entryId}/download` - Download a YAML file
- `GET /rooms/{roomId}/patches/{patchId}/download` - Download a generated patch file
- `GET /rooms/{roomId}/apworlds/{apworldId}/download` - Download an uploaded APWorld file
- `POST /rooms/{roomId}/apworlds/{apworldId}/delete` - Delete an uploaded APWorld file
- `GET /rooms/{roomId}/download` - Download all entries as ZIP
- `POST /rooms/{roomId}/generate` - Generate a multiworld from the room's YAMLs and APWorlds
- `POST /rooms/{roomId}/upload-game` - Upload an APWorld game file
- `POST /rooms/{roomId}/generated-game/delete` - Delete the room's generated game bundle
- `GET /rooms/{roomId}/generated-game/download` - Download the generated game bundle
- `GET /rooms/{roomId}/walkthrough/download` - Download the generated walkthrough
- `POST /rooms/{roomId}/delete` - Delete a room (admin only)

## License

This project is licensed under the terms specified in the repository.

## Contributing

Contributions are welcome! Please feel free to submit issues or pull requests.
