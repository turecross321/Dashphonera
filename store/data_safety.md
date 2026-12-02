# Dashphonera: Play Console declarations

Suggested answers for the Play Console "App content" section. They assume the release build matches the privacy
policy: no `INTERNET` permission, no accounts, no analytics, ads or crash-reporting SDKs, no map tiles, no network
geocoding fallback. Check this again against the final manifest and dependencies before submitting.

---

## 1. Data safety

### The rule that decides the answers

Play defines **collection** as data transmitted **off the device** by your app (including by libraries or SDKs bundled
in it). Data that is only processed on the device, even when it is stored there, is **not** collected and does not
have to be declared. **Sharing** means transferring data to a third party, but transfers the user starts themselves
(for example the Android share sheet) are exempt.

Applied to Dashphonera:

| Data | What happens | Collected? |
|---|---|---|
| Video (road / cabin camera) | Recorded and stored on the phone | No: never leaves the phone through the app |
| Audio (microphone) | Recorded into the clips on the phone | No |
| Precise location (GPS speed and position) | Stored with clips on the phone, drawn as speedometer and route | No (but see the Geocoder point) |
| Settings, chosen car (Bluetooth device) | Stored on the phone | No |
| Exported or shared clips | Sent where the user chooses, through Android's share sheet or saved to the gallery | No: user-initiated transfer, exempt |

### The Geocoder point (decide this honestly)

The clip list shows place names. The app passes the clip's first and last GPS position to Android's built-in
`android.location.Geocoder`. Dashphonera does not send anything itself (it has no internet permission), but on most
phones the Geocoder is implemented by Google Play services, which sends those coordinates to Google to look up the
name. Play services is a separate system app, not a library bundled in Dashphonera.

There are two defensible ways to answer:

- **A. "No data collected or shared" (recommended if you accept the reading above).** The app itself transmits
  nothing; the lookup is done by a system service the app calls, comparable to other platform APIs. The privacy policy
  still discloses the Geocoder lookup plainly, so the user is told either way.
- **B. Conservative: declare it.** If you would rather not rely on that reading, declare:
  - Data type: **Location → Precise location**
  - Collected: **Yes**. Shared: **No** (Google handles the request as the provider of the system service).
  - Processed ephemerally: **Yes** (the app only needs the returned place name; it does not keep anything off the
    phone). Note that you cannot see or guarantee how Google processes the request.
  - Required or optional: **Optional** (place names are only shown when a geocoder is available; recording works
    without it). Only say "users can choose" if there is actually a setting to turn place names off; otherwise answer
    "required".
  - Purpose: **App functionality**.

Pick one and keep the privacy policy consistent with it (the current policy text works with both).

### Form answers (option A)

- Does your app collect or share any of the required user data types? **No**
- With "No", Play skips the data type and security questions, and the listing shows "No data collected" and
  "No data shared with third parties".

### Security practices (only asked if you choose option B)

- Is all user data collected by your app encrypted in transit? The only transfer is Google Play services' geocoding
  request, which is made by Google's code, not Dashphonera's. Answer **Yes** only if you are comfortable relying on
  Google's service using HTTPS; the app has no network code of its own to point to.
- Do you provide a way for users to request that their data is deleted? The developer holds no user data. All data the
  app stores is on the phone and is deleted by deleting clips, clearing app storage or uninstalling. Answer according
  to the form's wording; describe it as "data is stored only on the device; users delete it in the app or by
  uninstalling".
- Independent security review: **No**.

### Account deletion

Not applicable: the app has no accounts.

---

## 2. Content rating (IARC questionnaire)

- Category: **All other app types** (utility / tool; not a game, not social, not a browser).
- Violence, fear, sexuality, crude humour, profanity, controlled substances (alcohol, tobacco, drugs): **No** to all.
  The app's own content is a recording tool; it contains no such content.
- Gambling or simulated gambling: **No**.
- Does the app let users interact or exchange content with other users (chat, posting, user-generated content shown to
  others)? **No.** Clips can be shared to other apps through Android's share sheet, but Dashphonera has no users,
  profiles, feeds or messaging, and shows no one else's content.
- Does the app share the user's current physical location with other users? **No.** Location is stored only with the
  user's own clips on the phone. (An exported clip can show the drawn route and speed if the user chooses that layout
  and shares it; that is user-initiated sharing to another app, not location sharing between users of Dashphonera.)
- Digital purchases: **No**.
- Unrestricted internet / web browser: **No** (the app has no internet access).

Expected result: the lowest rating in most regions (for example PEGI 3 / ESRB Everyone). The questionnaire does not
ask about camera, microphone or location use as such; those are covered by the permissions, the Data safety section
and the privacy policy. Target audience below is set separately to adults.

---

## 3. Target audience and content

- Target age groups: **18 and over** only. The app is a tool for drivers, and recording in a car while driving is an
  adult use case.
- Could the app unintentionally appeal to children? **No** (no characters, games or child-oriented content).
- The store listing should not use imagery aimed at children.

## 4. Ads

- Does your app contain ads? **No.** No ad SDKs are included.

## 5. App access

- **All functionality is available without special access.** There is no login, account, subscription or
  location-restricted content.
- Optional note for reviewers (the Play Console allows instructions): "No login. Grant camera, microphone, location,
  notifications and nearby devices permissions in the Settings tab, then press Start on the Dash cam tab. The Android
  Auto screens can be tested with the Android Auto Desktop Head Unit; the 'Start the dash cam?' suggestion appears when
  a Bluetooth car audio / hands-free device connects."

## 6. Other App content declarations

- News app: **No**. Health app: **No**. Financial features: **No**. Government app: **No**.
- Advertising ID: **No**, the app does not use it.

---

## 7. Foreground service permissions

`DashcamService` runs as one foreground service with the types **camera**, **microphone** and **location**. It starts
only when the user taps Start in the app, the "Start the dash cam?" notification or Dashphonera on the Android Auto
screen, shows an ongoing notification with Save and Stop for as long as it runs, and stops when the user taps Stop
(or by the auto-stop rule when Android Auto has been disconnected for about 10 minutes and the car is not moving).
Play asks for a use case and a description per type, plus a link to a short video showing the feature; record a
video showing: Start, screen off while recording, the notification, Save, Stop.

### FOREGROUND_SERVICE_CAMERA

- Use case: continuous video recording started by the user (choose the dropdown option closest to "recording video /
  camera use that continues when the app is not visible", or "Other" with this text).
- Description: "Dashphonera is a dash cam. After the user taps Start, it records the road through the rear camera,
  and optionally the cabin through the front camera, into a rolling buffer on the phone so the user can save the last
  few minutes after an incident. Recording must continue while the screen is off, the phone is locked or the user is
  using navigation or Android Auto, which is why it runs in a camera foreground service. The service shows an ongoing
  notification with Save and Stop for the whole time and stops when the user taps Stop. It is never started without a
  user action."
- Impact if deferred or interrupted: footage of the drive would be missing, so the user could not save a clip of an
  incident that just happened. The task cannot be deferred or run by WorkManager.

### FOREGROUND_SERVICE_MICROPHONE

- Use case: recording audio together with user-initiated video recording.
- Description: "If the user turns on sound recording (optional), Dashphonera records the microphone into the same
  dash cam clips as the camera video, for as long as the user-started recording runs. It uses the same foreground
  service and ongoing notification as the camera and stops when the user taps Stop. Audio is stored only on the phone
  in the rolling buffer; only clips the user saves are kept."
- Impact if deferred or interrupted: saved clips would have no sound or a gap in the sound.

### FOREGROUND_SERVICE_LOCATION

- Use case: recording GPS speed and position during user-initiated recording.
- Description: "While a user-started dash cam recording runs, Dashphonera reads GPS about once per second to record
  speed and position with the video. This is shown in the clip player as a speedometer and a drawn route, and is used
  to stop recording automatically after the user has left the car (Android Auto disconnected for about 10 minutes and
  the car not moving). Location is used only while this foreground service runs, with its ongoing notification. The
  app does not request background location, and the data stays on the phone."
- Impact if deferred or interrupted: clips would have no speed or route, and auto-stop could not tell whether the car
  is still moving.

Note: the code also declares a `shortService` type, used only to end the service cleanly if Android refuses to start
the camera from the background. It needs no permission declaration, but mention it if the review asks.

---

## 8. Location permission justification

Play's separate location permissions declaration form is only required for **background** location
(`ACCESS_BACKGROUND_LOCATION`), which Dashphonera does not request. If a reviewer or the in-app disclosure needs a
justification, use:

"Dashphonera requests precise location to record GPS speed and position together with dash cam video. Speed is shown
as a speedometer and speed graph, position as a drawn route in the clip player, and both are used to stop recording
automatically once the user has left the car. Location is read only while the user has started a recording, through a
foreground service with a visible notification. The data is stored only on the phone with the user's clips; the app
has no internet access. Recording works without location; the clips then have no speed or route."

Approximate location is also listed in the manifest because Android requires it alongside precise location; the app
asks for precise location because speed and route need GPS accuracy.
