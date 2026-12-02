# Contributing

Thank you for helping. Issues and pull requests are welcome.

## Before your first pull request: the contributor agreement

adb-relay is dual-licensed (GPL-3.0-or-later for everyone, and a commercial license on request; see
[`LICENSING.md`](LICENSING.md)). Dual licensing is only possible when one owner holds the copyright
to all of the code. So contributions are accepted on this condition, which you confirm by adding
the line below to your pull request description:

> I have the right to submit this contribution, and I assign its copyright to the adb-relay
> copyright holder (Arik W., https://wzmn.net), who may license it under the GPL-3.0-or-later and under other licenses,
> including commercial ones. The contribution will always remain available under the
> GPL-3.0-or-later.

*If your employer may own code you write, ask them first, and open an issue before sending code:
we will sort out a formal agreement with them.*

## Practical notes

- The app is plain Java with no libraries and no Gradle; keep it that way. Build: see `app/build.sh`.
- Never commit addresses, keys or certificates: they live in `local.env` and `relay/tls/`, both ignored.
- No analytics or telemetry, and no network connections other than the one call to your own computer.
