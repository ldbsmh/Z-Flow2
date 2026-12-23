# NativeComplements source attribution

The floating-window engine is derived from NativeComplements:
https://github.com/AIXINJUELUOAI/NativeComplements

The task bounds-history recovery and the principle of withholding owned transition
changes from Shell were adapted with reference to revision
f2c354c47d904bf51521fcf08506db75d26f219e (Apache License 2.0).

Local changes preserve Z-Flow's task slots and limit transition withholding to
masked background closes, retaining native completion and foreign changes.

The upstream NOTICE remains available at:
https://github.com/AIXINJUELUOAI/NativeComplements/blob/f2c354c47d904bf51521fcf08506db75d26f219e/NOTICE.md

Geometry and gesture parameters in the inherited engine also refer to the
Nameless-AOSP / SunOS sources identified by that upstream NOTICE:
Copyright (C) 2023-2024 The Nameless-AOSP Project, Apache-2.0.

Apache License 2.0: https://www.apache.org/licenses/LICENSE-2.0
