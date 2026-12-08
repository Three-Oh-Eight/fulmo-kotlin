# fulmo-kotlin

Consent-aware app analytics for [Fulmo](https://fulmo.io) on Android. The SDK sends screens and
events to your own Laravel backend (`POST {backend}/fulmo/app`, served by
`three_oh_eight/laravel-fulmo`), which resolves the consent tier and forwards them to Fulmo as a
signed consent source. The wire contract is `docs/app-ingest.md` in the Fulmo repository (v1).

## Install

The library is published via [JitPack](https://jitpack.io/#Three-Oh-Eight/fulmo-kotlin). Add the
JitPack repository in `settings.gradle.kts`:

```kotlin
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io")
    }
}
```

Then add the dependency to your app module:

```kotlin
dependencies {
    implementation("com.github.Three-Oh-Eight:fulmo-kotlin:0.1.1")
}
```

Requirements: minSdk 31, compileSdk 37, AGP 9, Kotlin 2.4.

## Use

```kotlin
class DialedApp : Application() {
    override fun onCreate() {
        super.onCreate()
        FulmoAnalytics.configure(
            context = this,
            endpoint = "https://dialed.at/fulmo/app",
            appName = "Dialed",
            tokenProvider = { authRepository.currentAccessToken() }, // suspend, null = logged out
        )
        FulmoAnalytics.setConsent(analytics = settings.analyticsGranted) // after the in-app choice
    }
}

FulmoAnalytics.screen("/rides/detail", title = "Ride detail")
FulmoAnalytics.event("ride_saved", mapOf("kind" to "enduro"))
FulmoAnalytics.flush()
```

| Call | Behaviour |
|---|---|
| `configure(context, endpoint, appName, tokenProvider, requiresToken = true, options)` | once, from `Application.onCreate`; calls before it are ignored |
| `screen(path, title = null)` | a `page_view`; `path` is a screen template (`/rides/detail`), never an instance |
| `event(name, props = emptyMap())` | custom event; recorded only after analytics was granted |
| `setConsent(analytics)` | grant creates the install id and starts a session; withdrawal deletes the install id and every queued identified event |
| `flush()` | deliver now (respects backoff and the 404 pause) |

`FulmoOptions` sets the IO dispatcher, a base `OkHttpClient`, a `FulmoLogger`, and
`strictPathChecks` (default: throw `InvalidScreenPathException` in debuggable builds, log and drop
otherwise).

## Screen paths

`^/$|^(/[a-z][a-z0-9_-]{0,47}){1,8}$`, at most 256 characters, and no segment may look like an
identifier (`^[a-f0-9_-]{8,}$`). Map Compose navigation routes to templates with arguments
stripped: `rides/{rideId}` becomes `/rides/detail`.

## What it stores and sends

- **Tier 0** (no choice, or refused): no install id, no session id; only screens are queued.
  Custom events stay on the device (the backend would discard them).
- **Tier 1** (granted): `tid`, 8 SecureRandom bytes as 16 hex characters, in a DataStore under
  `noBackupFilesDir`; `sid`, a UUID v4 in memory, renewed on cold start and after more than 30
  minutes in the background, each announced by `app_open`. A stored `tid` is how the grant
  survives a restart; call `setConsent` on every start anyway.
- The queue is a JSON file in `noBackupFilesDir/fulmo/`: cap 500 (oldest unsealed events dropped
  first), events older than 55 minutes deleted unsent.
- Batches of up to 50 events with one consent claim, a stable `X-Fulmo-Batch-Id` across retries,
  fresh `sent_at` per attempt, gzip above 1 KiB, User-Agent `{AppName}/{version} (Android
  {release}; Phone|Tablet)`.
- Flush every 30 s in the foreground, at 20 queued events and on the move to the background
  (lifecycle observer plus an expedited WorkManager job). One request in flight.
- Responses per contract 7.2: 2xx delete, 404 drop and pause one hour, 429 `Retry-After` plus up
  to 10 % jitter, 5xx and transport errors exponential backoff with full jitter (base 2 s, cap 5
  min), other 4xx drop. On 401 or 403 the token provider is asked again: a different token gets
  one immediate retry; the same token (or a second rejection) keeps the batch and backs off with
  the same exponential backoff, so a rejected token is never re-sent on every flush. Any 2xx
  resets the backoff.
- Never: advertising id, Android ID, IP, account data. The token is fetched per attempt and never
  stored. Logs carry batch ids and counts only.

Play Console Data safety answers: [docs/data-safety.md](docs/data-safety.md).

## Development

```bash
./gradlew ktfmtFormat test detekt
./gradlew :fulmo-analytics:publishReleasePublicationToMavenLocal
```

## License

MIT, see [LICENSE](LICENSE).
