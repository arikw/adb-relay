# Licensing

Copyright (C) 2026 Arik W. (https://wzmn.net)

adb-relay is offered under two licenses. Pick the one that fits.

## 1. GNU GPL v3.0 or later — free

The default, in [`LICENSE`](LICENSE). Anyone may use, change and redistribute adb-relay, for any
purpose, commercial included, on the GPL's conditions: what you distribute that is based on adb-relay
must be released under the GPL too, with its complete source code.

## 2. Commercial license — on request

For using adb-relay, or code from it, in a product whose source you do not want to release under the
GPL (a closed-source app, a bundled product, a customised build for a customer).

To ask for one, [open an issue](https://github.com/arikw/adb-relay/issues) on GitHub.

## Why both

The GPL keeps adb-relay and everything built on it open. Companies that need to keep their code
closed can still use it, by agreement. This only works because the copyright of all of adb-relay's
code is held by one owner; see [`CONTRIBUTING.md`](CONTRIBUTING.md).

## Third-party software

The repository contains only adb-relay's own code; the app uses no libraries. At run time the
containers pull software that keeps its own license and is not covered by this dual licensing:
socat (GPL-2.0) in `docker.io/alpine/socat`, and adb from Alpine's `android-tools` package
(Apache-2.0) on Alpine Linux.
