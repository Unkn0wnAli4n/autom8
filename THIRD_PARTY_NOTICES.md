# Third-party notices

Autom8 uses these libraries without modifying their sources. Original licences and notices are also included in the dependencies' distributed artifacts where provided.

- [LuaJava 4.1.0](https://github.com/gudzpoz/luajava/tree/v4.1.0): MIT; native Lua 5.4, [Lua licence](https://www.lua.org/license.html), MIT.
- [Sora Editor 0.24.7](https://github.com/Rosemoe/sora-editor): LGPL 2.1 or later. Source and build instructions are available in the linked project; Autom8's Gradle configuration identifies the exact replaceable Maven artifacts. Redistribution must preserve LGPL rights and provide corresponding source/relinking material as required by that licence.
- [VS Code Lua grammar and language configuration](https://github.com/microsoft/vscode/tree/main/extensions/lua): MIT, Copyright Microsoft Corporation. Files `lua.tmLanguage.json` and `lua-language.json` are copied from that source.
- [AndroidX and Jetpack Compose](https://android.googlesource.com/platform/frameworks/support/): Apache 2.0.
- [Shizuku API 13.1.5](https://github.com/RikkaApps/Shizuku-API): MIT. Optional provider integration.
- [OkHttp](https://github.com/square/okhttp): Apache 2.0.
- [libadb-android 3.1.1](https://github.com/MuntashirAkon/libadb-android): Apache 2.0 (dual-licensed with GPL 3.0 or later; used under Apache 2.0). Used to install the watch app over a watch's wireless debugging. It brings [spake2-java 2.2.1](https://github.com/MuntashirAkon/spake2-java): LGPL 3.0. Source and build instructions are in the linked project; Autom8's Gradle configuration identifies the exact replaceable artifact.
- [Conscrypt 2.5.3](https://github.com/google/conscrypt): Apache 2.0.
- [Bouncy Castle 1.81](https://www.bouncycastle.org/): MIT.
- [Kotlin and kotlinx.coroutines](https://github.com/JetBrains/kotlin): Apache 2.0.
- [llama.cpp](https://github.com/ggml-org/llama.cpp) and [whisper.cpp](https://github.com/ggml-org/whisper.cpp): MIT. Fetched at the pinned commits in `third_party/` by `scripts/prepare-native.sh` and built into the app's native library. Licence text: `third_party/llama.LICENSE`.
- [Cactus Needle 3](https://huggingface.co/Cactus-Compute/needle3): Apache 2.0. The static library, header and model are included unmodified (`third_party/needle/`, `app/src/main/assets/needle3.cact`), with checksums in `third_party/needle/artifacts.json` and the licence in `third_party/needle/LICENSE`.
- [Audio8 TTS](https://huggingface.co/litert-community/Audio8-TTS-Realistic-0.6b): MIT (`third_party/audio8.LICENSE`). Models are downloaded on the device when you ask for them; none are bundled.
- [LiteRT](https://github.com/google-ai-edge/LiteRT) and [ONNX Runtime](https://github.com/microsoft/onnxruntime): Apache 2.0 and MIT.
- [ML Kit](https://developers.google.com/ml-kit) (text recognition, barcode scanning, GenAI Prompt API) and Google Play services code scanner: Google's terms for those SDKs.
- [Anthropic Java SDK](https://github.com/anthropics/anthropic-sdk-java): MIT.
- [JavaMail for Android](https://javaee.github.io/javamail/Android): CDDL 1.1 / GPL 2 with Classpath Exception.
- [three.js](https://github.com/mrdoob/three.js) and [matter.js](https://github.com/liabru/matter-js): MIT. Licence texts are beside the files in `app/src/main/assets/render/`.

Microsoft asset licence:

Copyright (c) Microsoft Corporation. All rights reserved.

Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
