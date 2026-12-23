# Third-party notices

SGline's own code is distributed under [APACHE2.0NC-1.0](LICENSE) (Apache 2.0 terms with an Anthropic exclusion: https://github.com/tacticodotai/apache2.0nc). The following components retain their own notices and terms.

| Component | Material in this tree | License and attribution |
| --- | --- | --- |
| huarangmeng/latex 1.9.1 | [Kotlin formula sources](math/src/main/kotlin/com/hrm/latex/) forked from release-1.9.1 (commit `d13302c37551d374fbc559cd20149c5ad876fab1`): base, parser and renderer pieces, adapted for SGline layout and source ranges. See the [fork description](math/README.md). | [MIT](math/LICENSE-latex.txt), also included in the [APK assets](math/src/main/assets/sgmath/licenses/huarangmeng-latex-MIT.txt) |
| QuickJS-ng | [C sources](ai/src/main/cpp/quickjs/) and Android JNI integration | [MIT](ai/src/main/cpp/quickjs/LICENSE), also included in the [APK assets](ai/src/main/assets/licenses/QuickJS-ng-MIT.txt) |
| KaTeX fonts | [19 TrueType faces](math/src/main/assets/sgmath/fonts/) used by the formula renderer, byte-identical to the official KaTeX 0.16.44 fonts, and the generated [font metrics](math/src/main/kotlin/com/hrm/latex/renderer/font/FontData.kt) from the official KaTeX 0.16.44 package ([rebuild tool](tools/math-fonts/README.md)) | [Font attribution and reserved names](math/src/main/assets/sgmath/licenses/KaTeX-fonts-NOTICE.txt), [SIL Open Font License 1.1](math/src/main/assets/sgmath/licenses/SIL-OFL-1.1.txt) and the additional [KaTeX MIT](math/src/main/assets/sgmath/licenses/KaTeX-MIT.txt) |
| Noto Sans SC | [Variable TrueType font](app/src/main/res/font/noto_sans_sc.ttf) for the Android interface, subsetted with a weight range of 400–700. Copyright 2014–2021 Adobe, Reserved Font Name “Source”. | [SIL Open Font License 1.1](app/src/main/assets/licenses/NotoSansSC-OFL.txt), included in the APK |
| Gradle wrapper | [Wrapper scripts](gradlew) and [bootstrap files](gradle/wrapper/) | Apache License 2.0 |

AndroidX libraries including Compose and Ink, Kotlin, and kotlinx.coroutines are resolved by Gradle under Apache License 2.0. The module build files list direct dependencies. The formula engine uses Kotlin and Android Canvas. QuickJS-ng retains its C/JNI bridge. The [layout comparison](tools/layout_compare/run.mjs) runs KaTeX on the host. The APK includes the font files, generated metrics and their licenses.

## huarangmeng/latex (MIT)

The forked sources in `math/src/main/kotlin/com/hrm/latex/` retain the upstream MIT license. Full copies ship at [math/LICENSE-latex.txt](math/LICENSE-latex.txt) and [math/src/main/assets/sgmath/licenses/huarangmeng-latex-MIT.txt](math/src/main/assets/sgmath/licenses/huarangmeng-latex-MIT.txt).

```text
MIT License

Copyright (c) 2026 huarangmeng

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```
