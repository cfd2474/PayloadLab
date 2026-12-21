# Payload Lab

An Android app for DJI controllers (RC Plus, RC Pro) that helps decode third-party PSDK payloads (lights, speakers, drop kits) whose controls don't reach other apps. It records what the payload reports, reads its control values, tests one control at a time, and writes everything to a report to attach to a GitHub issue.

Built on DJI Mobile SDK 5.21 (package `com.atakpilot2.payloadlab`).

## Safety

Steps 1–2 only read from the payload: they're fine on the ground with the propellers on and the motors off. **Send** and **Send raw** (steps 3–4) can make a payload act (switch a light, open a hook): use them only with the propellers off, nothing hanging from any hook, and people clear. Each one asks for confirmation first.

Close DJI Pilot 2 and ATAKPilot2 before opening Payload Lab: only one app can use the aircraft at a time.

## Using it

1. **Port**: pick the port the payload is on, and press Refresh if it isn't listed yet.
2. **Collect (read-only)**: **Run read-only check** does all of the following in about 3 minutes and saves the report to Downloads. Or run them one at a time:
   - **Snapshot**: every value the SDK has for that payload (name, firmware, control lists, control description, status text, light state…).
   - **Ask for controls / Fetch control file**: the requests ATAKPilot2 makes; the log shows what comes back.
   - **Probe**: reads control numbers 0 up to the highest number for each control type and lists the ones that answer. It never changes anything.
3. **Test one control**: choose the type, number and value, press **Send…**, then record what happened (**Nothing** or **Something…** with a description). The log shows the readable values before and after, and any messages the payload sent.
4. **Raw data** (advanced): sends hex bytes on the payload's data channel.
5. **Report**: **Share report** or **Save to Downloads**, then attach the .txt file to the GitHub issue. Add notes at any point (e.g. what Pilot 2 shows for that payload).

Everything the payload reports on its own (status text, data frames, light state, control lists) is logged as it changes.

## Building

1. Copy `app-keys.properties.template` to `app-keys.properties` and put in the DJI SDK app key registered for `com.atakpilot2.payloadlab` at developer.dji.com. Without it the app runs but can't reach the aircraft.
2. For release builds, copy `keys.properties.template` to `keys.properties` and fill in the signing key.
3. `./gradlew :app:assembleRelease` (or `assembleDebug`). Unit tests: `./gradlew :app:testDebugUnitTest`.

The SDK registers over the internet the first time the app starts on a controller.
