# AutoMod B — repetitive announcements

The standalone AutoMod B script is retired. Use only [AutoMod V4](../../lua-examples/automod_v4.lua), updating the existing script without changing its ID or approvals. Do not install or activate legacy AutoMod scripts concurrently.

- B1: ordinary announcement engine (historical command `/lua mod motore b on|off`, alias `b1`).
- B2: new 60-minute observation, 3 occurrences, 75%, at least 5 minutes between first and last; six-hour conversation veto. Defaults to monitor, `/lua mod motore b2 live|monitor|off`.
- C: independent behavioral observation, `/lua mod motore c live|monitor|off`.

See the [AutoMod V4 guide](../../lua-examples/AUTOMOD_V4.md) for parameters, migration and limits. Legacy sources remain in Git history and as regression fixtures, not as importable examples.
