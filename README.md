# Payload Lab

An Android app for DJI controllers (RC Plus, RC Pro) that helps decode third-party PSDK payloads (lights, speakers, drop kits) whose controls don't reach other apps. It records what the payload reports, finds its controls, tests them one at a time, and writes everything to a report to attach to a GitHub issue.

Built on DJI Mobile SDK 5.21 (package `com.atakpilot2.payloadlab`).

## Safety

Use it on the ground with the motors off; the propellers can stay on. **Find controls**, **Test found controls**, **Send** and **Send raw** make the payload act (switch a light, move, make a sound, open a hook): people clear, nothing hanging from a hook, and don't look into a light. The app asks before it starts, and sends nothing while the aircraft reports its motors on.

Close DJI Pilot 2 and ATAKPilot2 before opening Payload Lab: only one app can use the aircraft at a time.

## Using it

1. **Port**: pick the port the payload is on, and press Refresh if it isn't listed yet.
2. **Find controls**: sends a mild command to every control number (off for switches and buttons, the middle for sliders, the first item for lists) and lists the ones the payload accepts. This can work for payloads whose control file doesn't download. Then **Test found controls** works each one in turn and asks what it did. If one of the switches is a light, it's on while the rest are tested, so brightness and power show. If none is, whatever showed nothing gets a second try with the first such switch on, in case it's a lock. The report saves to Downloads after both. If a scan command changes the payload's status text for good (e.g. its language), the app puts that setting back. **Side channels** checks the onboard-device values and DJI's data pipeline (MOP).
3. **Collect (read-only)**: **Run read-only check** takes a snapshot of every value the SDK has for the payload, asks for its controls, and probes their values. The SDK refuses to read controls whose file it doesn't have, so an empty probe doesn't mean the payload has none.
4. **Test one control**: choose the type, number and value, press **Send…**, then record what happened.
5. **Raw data** (advanced): sends hex bytes on the payload's data channel.
6. **Report**: **Share report** or **Save to Downloads**, then attach the .txt file to the GitHub issue. Add notes at any point.

Everything the payload reports on its own (status text, data frames, light state, control lists) is logged as it changes.

## Building

1. Copy `app-keys.properties.template` to `app-keys.properties` and put in the DJI SDK app key registered for `com.atakpilot2.payloadlab` at developer.dji.com. Without it the app runs but can't reach the aircraft.
2. For release builds, copy `keys.properties.template` to `keys.properties` and fill in the signing key.
3. `./gradlew :app:assembleRelease` (or `assembleDebug`). Unit tests: `./gradlew :app:testDebugUnitTest`.

The SDK registers over the internet the first time the app starts on a controller.
