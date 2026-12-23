# 直播同传（LiveTranslator）

独立的 Android 应用，与本仓库的 v2rayNG 互不依赖。看直播时采集手机声音，把英语、韩语、日语、泰语实时译成简体中文，并显示在悬浮窗里。

## 使用

需要 Android 10 以上、arm64 手机。

1. 安装 APK，选择直播语言，点“下载模型”（韩语约 76 MB，英/日/自动约 240 MB，泰语直播约 160 MB，泰语影视约 118 MB，另有高质量翻译模型约 1.35 GB，或小巧的 Google 模型）。
2. 点“开始翻译”，按提示允许悬浮窗、录音和屏幕录制。应用只读取声音，不保存画面或录音。
3. 切到直播应用即可。拖悬浮窗顶部可移动，拖右下角改变宽高：窗口越大，看到的翻译越多；在字幕上滑动可翻看前面的内容，点字幕可隐藏按钮。功能按钮或缩小后的圆点会打开侧边菜单，可切换语言、内录/麦克风、双语/译文、字号、字幕颜色（白、黑、红、蓝、橙，背景自动配合）、朗读和暂停。
4. “翻译记录”按每次直播保存，可导出为 TXT。

直播应用可以禁止内录，此时悬浮窗显示“无声”，请外放声音并改用麦克风。

## 工作方式

- 语音识别在手机上完成：[sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx)，韩语和“泰语 · 直播聊天”用 Zipformer，英语、日语和自动识别用 SenseVoice，“泰语 · 影视节目”用 iApp 的 [OpenThai2.1 ASR Edge](https://huggingface.co/iapp/OpenThai2.1-ASR-Edge-20261205)（OpenThai Community License 1.1，手机直接从发布者处下载，本仓库不分发）。
- 翻译默认在手机上完成。内存 8 GB 以上的手机默认用腾讯 [Hy-MT3 1.8B](https://huggingface.co/tencent/Hy-MT3-1.8B-GGUF)（Apache-2.0），由 [llama.cpp](https://github.com/ggml-org/llama.cpp)（MIT）运行，会联系前几句，只计算新增的内容，手机发热时暂停“边说边译”；其余手机默认用 Google ML Kit，质量有限。可在“设置 → 离线翻译”切换。大模型未就绪、出错或跟不上时改用 ML Kit（如已下载）。
- 也可以用在线 AI：在“设置 → AI 翻译”选择服务、填写自己的 API 密钥、从列表选择模型，译文会联系前文、通顺得多。内置 Claude、Gemini、OpenAI、DeepSeek、通义千问、智谱、豆包、Kimi、硅基流动、OpenRouter 和 Grok；中转站、其他服务以及家里电脑上的 Ollama、LM Studio 选“自定义 / 中转站”，只填网址，接口格式（OpenAI、OpenAI Responses、Claude、Gemini）会自动识别。识别出的文字会发送给该服务并由其收费，失败时自动改用离线翻译。
- 泰语错字率（同一批录音，越低越好；录音量不大，仅供参考）：

  | 模型 | 电视和网络视频 | 带背景音乐 | 电话聊天 |
  | --- | --- | --- | --- |
  | 泰语 · 直播聊天 | 14.1% | 14.9% | 18.9% |
  | 泰语 · 影视节目 | 11.0% | 13.9% | 32.3% |
  | 高精度识别（VISAI） | 8.1% | 9.1% | 18.0% |
- 应用内的“中国大陆使用通告”列出哪些功能在中国大陆能用；内容按下载来源和服务的开放地区整理，没有在当地逐项实测。
- 内存 8 GB 以上的手机默认使用“高精度识别”：每句说完后由 [Cohere Transcribe 2.0 Nano](https://huggingface.co/CohereLabs/cohere-transcribe-2.0-nano)（Apache-2.0，[社区转换版](https://huggingface.co/sakurasui/cohere-transcribe-2.0-nano-sherpa-onnx-int8)，约 512 MB）再听一遍，支持韩、日、英；泰语由 [VISAI OpenSpeech](https://huggingface.co/reclusive908/visai-openspeech-ctc-web)（CC BY-SA 4.0，社区压缩版，约 170 MB）再听一遍。魔搭没有这两个模型，只能从 Hugging Face 或其镜像下载。
- 其他模型从魔搭（ModelScope）下载，中国大陆可直接使用；失败或太慢时改用 Hugging Face 和 hf-mirror.com。每个文件都核对 SHA-256，来源不同内容也完全相同。

## 构建

安装 JDK 17+、Android SDK、NDK 29.0.14206865、CMake 3.22+ 和 Ninja，然后（首次构建会用 git 下载 llama.cpp；已有源码时可用 `LLAMA_SOURCE_DIR` 指定）：

```sh
./gradlew :app:assembleRelease   # app/build/outputs/apk/release/app-release.apk
./gradlew :app:testDebugUnitTest
```

Release 默认用本机的调试密钥签名。换一台机器构建的 APK 签名不同，不能覆盖安装；正式分发请改用自己的密钥。

用真实模型和录音测试识别：把 `SPEECH_TEST_DIR` 指向一个文件夹，其中包含 `silero_vad.onnx`、`lib/`（sherpa-onnx 的 Linux JNI 库，以及由 `raw_speech_model.cpp` 编译的 `librawspeech.so`）、
`models/sense_voice/`、`models/korean/` 和 `models/thai/`（sherpa-onnx 发布的模型包内容，含 `test_wavs/`）。未设置时跳过这些测试。

用真实模型测试翻译：把 `LOCAL_MODEL_TEST_DIR` 指向一个文件夹，其中包含 `model.gguf`、`liblocaltranslator.so` 和 `bin/`（用电脑的编译器构建 `app/src/main/cpp` 得到）。未设置时跳过。
