# Google Play Data safety: fulmo-kotlin

Answers for the Play Console Data safety form covering what this SDK collects. The host app adds
its own answers for everything else it does. Based on the Fulmo app ingest contract v1
(`fulmo/docs/app-ingest.md`).

## Data collection and security

| Question | Answer |
|---|---|
| Does your app collect or share any of the required user data types? | Yes (app activity) |
| Is all of the user data collected by your app encrypted in transit? | Yes (HTTPS to the host app's backend, then to Fulmo) |
| Do you provide a way for users to request that their data is deleted? | Yes: withdrawing analytics in the app deletes the install id and every queued identified event; Fulmo's "right to be forgotten" flow covers stored data |

## Data types

| Category | Type | Collected | Shared | Processing | Required or optional | Purpose |
|---|---|---|---|---|---|---|
| App activity | App interactions (screens viewed, custom events) | Yes | No | Not ephemeral | Optional at tier 1+; screens only, cookieless, at tier 0 | Analytics |
| App info and performance | none | No | No | | | |
| Device or other IDs | none (see below) | No | No | | | |
| Location | none sent by the SDK (the backend derives country and, at tier 1+, region from the request) | No | No | | | |
| Personal info, financial, health, messages, photos, audio, files, calendar, contacts, web browsing | none | No | No | | | |

**Shared: No.** Fulmo is the host app's own analytics processor, reached through the host app's
own backend; the data is not transferred to a third party for its own purposes.

**Linked to the user's identity: No at tier 0.** Without an in-app choice (or after refusal) the
SDK sends screens without any identifier; Fulmo derives a daily rotating cookieless hash from the
request IP and the generic User-Agent, which cannot be linked to a person or to the next day. At
tier 1+ (analytics granted) the SDK sends a random install id (`tid`, 16 hex characters, not
derived from the account or the device) and a session id; the backend never forwards the account
id, email or token, so the analytics data is pseudonymous and not linked to the account.

**Device or other IDs: No.** The SDK never reads the advertising id (AAID), Android ID, IMEI or
push tokens. The `tid` is an app-scoped random value created only after consent, excluded from
backup, deleted on withdrawal; it is declared under App interactions, not as a device id.

**Optional.** Tier 1 collection starts only after the user grants analytics in the app; the user
can withdraw at any time in the app settings.
