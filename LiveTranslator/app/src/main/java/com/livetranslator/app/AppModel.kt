package com.livetranslator.app

/** Models downloaded on first use. Hashes are pinned, so any mirror can serve them. */
enum class AppModel(val repository: String, val files: List<ModelFile>) {
    /** English, Korean and Japanese. */
    SENSE_VOICE(
        "csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17",
        listOf(
            ModelFile("tokens.txt", 315_894, "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc"),
            ModelFile("model.int8.onnx", 239_233_841, "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51"),
        ),
    ),
    THAI(
        "yfyeung/icefall-asr-gigaspeech2-th-zipformer-2024-06-20",
        listOf(
            ModelFile("tokens.txt", 39_142, "dd5fc99e7251a7dff28d459d812607c6dd4a3acfd248bdd8d869a5c251fc44f5", "data/lang_bpe_2000/"),
            ModelFile("decoder-epoch-12-avg-5.int8.onnx", 1_308_690, "08c81d3be3d55c5b54094267785ca90ceb397d76c79c68250c63f136a088a187", "exp/"),
            ModelFile("joiner-epoch-12-avg-5.int8.onnx", 1_033_417, "6ee983924b39ed7d5a57a57963daeaaeafcfc2095f0eae5bb0446fbba34842cf", "exp/"),
            ModelFile("encoder-epoch-12-avg-5.int8.onnx", 154_671_320, "9ceb14519103b854bafb41b952ac0aaedc037825c9d5aa991a8849f93d8cfc7d", "exp/"),
        ),
    ),

    /** Tencent Hy-MT3 1.8B: translates between all supported languages. See [LocalModel]. */
    TRANSLATION(
        "tencent/Hy-MT3-1.8B-GGUF",
        listOf(ModelFile("Hy-MT3-1.8B-Q4_K_M.gguf", 1_348_432_160, "bae6e591103654ff43ef0de7d1492f6e6df1f955505f6bb2cc52e86fc399a942")),
    );

    val totalBytes: Long get() = files.sumOf { it.bytes }
}

/** @param remoteFolder folder inside the repository, ending in "/" when not empty. */
data class ModelFile(val name: String, val bytes: Long, val sha256: String, val remoteFolder: String = "")
