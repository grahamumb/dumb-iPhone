# ManageEngine MDM API — Phase 2 discovery

**Status: from public docs only, not yet tested against your server.**
Sources: ManageEngine MDM Plus API docs at <https://www.manageengine.com/mobile-device-management/api/>
(the Introduction, API Key, OAuth, Apps, Devices, Profiles and Blocklist apps pages). Checked 2026-09-22.

Until someone runs the checks at the bottom against the real server, the app uses
`ManualAppInstaller`: Claude still judges each request and the guardrails still apply, but the
ManageEngine steps are shown as console instructions. The final "is it installed?" step is
detected on the phone automatically.

## 1. Authentication

| Deployment | How | Header |
|---|---|---|
| **On-premises** | Admin → Integrations → **API Key Generation**. Keys last 6 months. | `Authorization: <api_key>` |
| **Cloud** (`mdm.manageengine.com`) | Zoho OAuth. Access tokens last about 1 hour and are renewed with a refresh token. Scopes look like `MDMOnDemand.MDMDeviceMgmt.ALL`. | `Authorization: Zoho-oauthtoken <token>` |

Base URL: `{ServerURL}/api/v1/mdm/...` on-prem, `https://mdm.manageengine.com/api/v1/mdm/...` on cloud.

> **Open question 1:** Is your server cloud or on-prem? On cloud, a static token in Settings won't
> work for long; the app would have to store a refresh token plus client ID and secret and renew
> the access token itself.

## 2. List apps in the repository
`GET /api/v1/mdm/apps` lists the apps and their `app_id`. Paginated (see the "Pagination" page).

## 3. Add a Play Store app by package name
`POST /api/v1/mdm/apps` adds a store or enterprise app. **The public docs don't show the payload for
adding a Google Play app by package name.** With Managed Google Play, approved apps usually sync
into the repository from Google rather than being added by API.

> **Open question 2:** Is Managed Google Play set up (Device Mgmt → App Repository → Managed Google Play)?
> **Fallback:** keep this step manual. The app shows the owner the exact package name to approve in the console.

## 4. Distribute to one device
- `POST /api/v1/mdm/apps/{app_id}/labels/{release_label_id}/devices`
  with body `{"device_ids": [<id>], "silent_install": true, "notify_user_via_email": false}`
- Alternative: `POST /api/v1/mdm/devices/{device_id}/apps`
- Get the `release_label_id` from `GET /api/v1/mdm/apps/{app_id}` (it's the app's version channel).

## 5. Update the app allowlist
The public API has **no allowlist endpoint**. The Blocklist API (`/api/v1/mdm/blacklist/...`) only
handles blocklists. On a device-owner Android phone, the allowlist normally sits inside a **profile**:
either a Kiosk (multi-app) payload or an app restrictions payload. Profiles can be edited:

1. `GET /api/v1/mdm/profiles/{profile_id}/payloads` lists the payloads (name + items).
2. `GET  .../payloads/{payload_name}/payloaditems/{payload_id}` fetches the current payload.
3. `PUT  .../payloads/{payload_name}/payloaditems/{payload_id}` saves the modified payload.
4. `POST /api/v1/mdm/profiles/{profile_id}/publish` publishes a new version.
5. `PUT  /api/v1/mdm/profiles/{profile_id}/update_all` redeploys to the associated devices.

> **Guardrail:** the spec says the app may only add or remove single apps from the allowlist. That
> means step 3 must be read-modify-write: change only the app list field, leave everything else
> byte-for-byte. A `PUT` replaces the whole payload, so a bug here could loosen the entire profile.
> Recommend a dedicated profile that *only* holds the Wisephone-managed app list, if ManageEngine
> allows combining it with your main restriction/kiosk profile.
>
> **Open question 3:** Which profile and payload holds your allowlist (kiosk or restrictions)? What
> is `payload_name`? Paste the output of step 1 (remove anything secret first) and this step can be
> wired up exactly.

## 6. Install status
- `GET /api/v1/mdm/devices/{device_id}/apps` lists the apps installed on the device.
- `GET /api/v1/mdm/devices/{device_id}/apps/{app_id}` gets one app's status.
- `POST /api/v1/mdm/devices/{device_id}/apps/refreshstatus` asks the device to report again.
- The phone can also check locally (the app already does this with PackageManager).

## 7. This phone's device ID
`GET /api/v1/mdm/devices?imei=<IMEI>` (also supports `serial_number=` and `search=` by name). The
result includes `device_id`. You can also copy it from the device's URL in the console.

## Removal
- `DELETE /api/v1/mdm/apps/{app_id}/devices/{device_id}` uninstalls from the device.
- Then take it out of the allowlist (step 5 in reverse).

## Checks to run before wiring the API in
Run these against your server with `curl`, from a computer (not the phone), and paste the results:

```bash
curl -s -H "Authorization: $TOKEN" "$SERVER/api/v1/mdm/devices?search=Galaxy"
```
```bash
curl -s -H "Authorization: $TOKEN" "$SERVER/api/v1/mdm/apps"
```
```bash
curl -s -H "Authorization: $TOKEN" "$SERVER/api/v1/mdm/profiles"
```
```bash
curl -s -H "Authorization: $TOKEN" "$SERVER/api/v1/mdm/profiles/<PROFILE_ID>/payloads"
```

After that, add a `ManageEngineAppInstaller` implementing `AppInstaller`
(`app/src/main/java/com/wisephone/apps/AppInstaller.kt`) and swap it in `AppContainer.kt`.
