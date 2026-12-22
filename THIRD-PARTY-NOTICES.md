# Third-party notices

SGline's own code is distributed under [APACHE2.0NC-1.0](LICENSE) (Apache 2.0 terms with an Anthropic exclusion: https://github.com/tacticodotai/apache2.0nc). The following components retain their own notices and terms.

| Component | Material in this tree | License and attribution |
| --- | --- | --- |
| QuickJS-ng | [C sources](ai/src/main/cpp/quickjs/) and Android JNI integration | [MIT](ai/src/main/cpp/quickjs/LICENSE), also included in the [APK assets](ai/src/main/assets/licenses/QuickJS-ng-MIT.txt) |
| RaTeX 0.1.16 | [Five Rust crates](math/native/crates/), layout tests and comparison tools. SGline changes include source mapping and binary display lists. See the [fork description](math/README.md). | [MIT](math/src/main/assets/sgmath/licenses/RaTeX-MIT.txt) |
| KaTeX fonts | [19 TrueType faces](math/src/main/assets/sgmath/fonts/) used by the formula renderer | [Font attribution and reserved names](math/src/main/assets/sgmath/licenses/KaTeX-fonts-NOTICE.txt) and [SIL Open Font License 1.1](math/src/main/assets/sgmath/licenses/SIL-OFL-1.1.txt) |
| Gradle wrapper | [Wrapper scripts](gradlew) and [bootstrap files](gradle/wrapper/) | Apache License 2.0 |

AndroidX libraries including Compose and Ink, Kotlin, and kotlinx.coroutines are resolved by Gradle under Apache License 2.0. The module build files list direct dependencies. [Cargo.lock](math/native/Cargo.lock) records the resolved Rust dependencies, whose individual licenses apply. The [KaTeX comparison tool](math/native/tools/layout_compare/package.json) uses a separate development dependency. The app renders formulas natively.
