# Dashphonera privacy policy

Last updated: 2 December 2026

This policy covers the Android app Dashphonera (package `ture.dashphonera`). It explains what the app records, where that
data goes, and how to delete it.

## Summary

- Dashphonera has no accounts, no ads, no analytics and no servers.
- The app does not have Android's internet permission, so it cannot send anything over the internet itself.
- Video, sound, speed and position are recorded and stored on your phone only.
- Data leaves your phone only when you export or share a clip yourself, and when Android's built-in geocoder looks up
  a place name (see "Place names" below).

## What the app records

While you are recording, Dashphonera records:

- **Video** from the rear (road) camera, and from the front (cabin) camera if you turn it on. The cabin camera can show
  the driver and passengers.
- **Sound** from the microphone, if you turn it on. This can include conversations in the car.
- **GPS speed and position**, about once per second, used for the speedometer, the route drawn in the minimap and the
  auto-stop rule.

Recording goes into a rolling buffer on your phone: older footage is overwritten continuously and only the parts you
save are kept. Location is used only while recording, by a foreground service with an ongoing notification. The app
does not ask for background location access.

The app also stores its settings and, if you choose one, which Bluetooth device is your car. Bluetooth is used only to
recognise when your car connects, so the app can suggest starting the dash cam.

## Where the data is stored

Saved clips, with their speed and position data, are stored in the app's own storage on your phone. They are deleted
if you uninstall the app. If you export a clip to the gallery, the video file is stored in your phone's Movies folder
and is managed like any other video on your phone.

Dashphonera does not upload clips or any other data anywhere. The developer receives no data from the app.

## Place names

The clip list shows where a clip was recorded (for example "Stockholm → Uppsala"). To get this name, the app passes the
first and last GPS position of the clip to Android's built-in Geocoder service. This service is part of the phone's
system, not of Dashphonera. On most phones it is provided by Google Play services, which sends the coordinates to
Google to look up the name. Google's handling of that request is covered by Google's privacy policy
(https://policies.google.com/privacy). If the phone has no geocoder, no place name is shown. The place name is then
saved with the clip on your phone.

## Sharing

Dashphonera shares nothing on its own. When you export or share a clip, you choose where it goes (for example a messaging
app or cloud storage), and that app's own privacy policy applies from then on. An exported video can include the cabin
camera, sound, the speedometer and the drawn route, depending on the layout you choose.

## Android Auto

On the car screen the app shows its recording status, save buttons and the list of saved clips. No video is shown in
the car. The app uses Android Auto's connection status to know when you have left the car, so it can stop recording.

## Deleting your data

- Delete individual clips in the app's Clips screen.
- Clear the app's storage in Android's settings, or uninstall the app, to delete all clips and settings.
- Videos you exported to the gallery or shared must be deleted where they are stored.

Since the developer holds no data about you, there is nothing to request or delete on the developer's side.

## Recording other people

Video and sound recordings can capture other people, inside and outside the car. Rules on recording, and on using or
publishing recordings, differ between countries. You are responsible for how you use the app and your recordings.

## Children

Dashphonera is meant for adult drivers and is not directed at children.

## Changes

If this policy changes, the new version will be published at this address with a new date.

## Contact

Questions about this policy: ture.publishing@gmail.com
