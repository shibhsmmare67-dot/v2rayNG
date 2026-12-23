package com.livetranslator.app

/**
 * Models downloaded on first use. Hashes are pinned, so any copy can serve them.
 * @property repository on Hugging Face, which is blocked in mainland China
 * @property revision version of that repository
 * @property modelScope repositories with the same files on ModelScope, which is not
 */
enum class AppModel(
    val repository: String,
    val modelScope: List<String>,
    val files: List<ModelFile>,
    val revision: String = "main",
) {
    /** English and Japanese, and Korean when the language has to be detected. */
    SENSE_VOICE(
        "csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17",
        listOf("mariolux/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17", "poloniumrock/SenseVoiceSmallOnnx"),
        listOf(
            ModelFile("tokens.txt", 315_894, "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc"),
            ModelFile("model.int8.onnx", 239_233_841, "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51"),
        ),
    ),
    /** Trained on everyday conversations: far fewer mistakes than SenseVoice, in half the time. */
    KOREAN(
        "k2-fsa/sherpa-onnx-zipformer-korean-2024-06-24",
        listOf("k2-fsa/sherpa-onnx-zipformer-korean-2024-06-24"),
        listOf(
            ModelFile("tokens.txt", 60_246, "016bdf0965029263b7ad01b742366ee542ef0bef38261510e8176ff6f2e9e668"),
            ModelFile("decoder-epoch-99-avg-1.int8.onnx", 2_844_692, "2cc8c04ea080a657c18ebc59702e6b049cef08163eba5d68ac5bf707925cb0fb"),
            ModelFile("joiner-epoch-99-avg-1.int8.onnx", 2_581_421, "eb654db1ea2cc9d63474855f65958b6059084692a9f2eb4f3812aceb1e416a20"),
            ModelFile("encoder-epoch-99-avg-1.int8.onnx", 70_784_728, "8b196d723421a0513c98ec25da2c43420c029e817f5e4a90b29ff80291c0af2b"),
        ),
    ),
    /** Best at everyday conversations, among the models that ModelScope has. */
    THAI(
        "yfyeung/icefall-asr-gigaspeech2-th-zipformer-2024-06-20",
        listOf("manyeyes/k2transducer-zipformer-th-onnx-offline-yfyeung-20240620"),
        listOf(
            ModelFile("tokens.txt", 39_142, "dd5fc99e7251a7dff28d459d812607c6dd4a3acfd248bdd8d869a5c251fc44f5", "data/lang_bpe_2000/"),
            ModelFile("decoder-epoch-12-avg-5.int8.onnx", 1_308_690, "08c81d3be3d55c5b54094267785ca90ceb397d76c79c68250c63f136a088a187", "exp/", "decoder.int8.onnx"),
            ModelFile("joiner-epoch-12-avg-5.int8.onnx", 1_033_417, "6ee983924b39ed7d5a57a57963daeaaeafcfc2095f0eae5bb0446fbba34842cf", "exp/", "joiner.int8.onnx"),
            ModelFile("encoder-epoch-12-avg-5.int8.onnx", 154_671_320, "9ceb14519103b854bafb41b952ac0aaedc037825c9d5aa991a8849f93d8cfc7d", "exp/", "encoder.int8.onnx"),
        ),
    ),

    /** OpenThai2.1 ASR Edge by iApp: a quarter fewer mistakes than [THAI] on television and online video. */
    THAI_VIDEO(
        "iapp/OpenThai2.1-ASR-Edge-20261205",
        listOf("iapp/OpenThai2.1-ASR-Edge-20261205"),
        listOf(
            ModelFile("tokenizer.model", 41_929, "c822212df292d1f21ed12733a45e5c6dc646e9cb566026f88f47ec7827b6f3a6", "onnx/", "onnx/tokenizer.model"),
            ModelFile(
                "ctc.onnx", 117_396_914, "3b61b8990762649bc0a1fe91645f5d28238d7ca7f71d2eb9a823bd02c19b91e3", "onnx/", "onnx/ctc.onnx",
                metadata = mapOf(
                    "model_type" to "EncDecHybridRNNTCTCBPEModel",
                    "vocab_size" to "2048",
                    "normalize_type" to "per_feature",
                    "subsampling_factor" to "8",
                    "version" to "1",
                    "model_author" to "iApp",
                ),
            ),
        ),
        "3791e157165e9f72d1c7010858de5228203be860",
    ),

    /**
     * VISAI OpenSpeech, made smaller by the community (CC BY-SA 4.0): the most accurate for every kind of Thai, but
     * slower, so it only hears finished sentences. ModelScope has no copy. See [RawSpeechModel].
     */
    THAI_PRECISE(
        "reclusive908/visai-openspeech-ctc-web",
        emptyList(),
        listOf(
            ModelFile("vocab.json", 283_816, "d1ca39e290165e4bbea55f4b92cb32f2f03bad1f0afac1d04bb1980f5c831185"),
            ModelFile("encoder_ctc_q4.onnx", 169_484_178, "9d6ac55f43cf517b26128eb7e0ae5d7e8e11c945205cad438ada91e5626ca072", "onnx/"),
        ),
        "e6c73b1635c7d7b78671abcd6650e4bbd0606c9c",
    ),

    /**
     * Cohere Transcribe 2.0 Nano, converted by the community (Apache-2.0): makes about half the mistakes of the
     * other models, but takes longer, so it only hears finished sentences. ModelScope has no copy.
     */
    PRECISE(
        "sakurasui/cohere-transcribe-2.0-nano-sherpa-onnx-int8",
        emptyList(),
        listOf(
            ModelFile("tokens.txt", 207_432, "21ab6cd6f8e45f78021764f2e904e66434ff3a82508463a7f0a218eada320899"),
            ModelFile("decoder.onnx", 383_733, "ff96a2ed6d20e01e09c5689e8521fab192511cf2c7fdff5bab7d51a001c9e9a4"),
            ModelFile("encoder.onnx", 2_434_985, "c4ef6ee9a3f15c99b3ee709de848e1336fc1cc4d64480ab2edae7abecf9bf76c"),
            ModelFile("decoder.onnx.data", 137_154_560, "31124db9a39256d88a4ca846cc627ad881b1b3a6a17cc663e660a4abbd5f552e"),
            ModelFile("encoder.onnx.data", 371_791_872, "3598ea22525ec29c7a4f59b13833fd98c68efb9df9cb84702de1c848307ddece"),
        ),
        "615e19a1b560ff4da70f1afb44bf6baf183f95f2",
    ),

    /** Tencent Hy-MT3 1.8B: translates between all supported languages. See [LocalModel]. */
    TRANSLATION(
        "tencent/Hy-MT3-1.8B-GGUF",
        listOf("Tencent-Hunyuan/Hy-MT3-1.8B-GGUF"),
        listOf(ModelFile("Hy-MT3-1.8B-Q4_K_M.gguf", 1_348_432_160, "bae6e591103654ff43ef0de7d1492f6e6df1f955505f6bb2cc52e86fc399a942")),
    );

    val totalBytes: Long get() = files.sumOf { it.bytes }
}

/**
 * @param remoteFolder folder inside the Hugging Face repository, ending in "/" when not empty.
 * @param modelScopeName path inside the ModelScope repositories
 * @param metadata added to an ONNX file after its hash was checked
 */
data class ModelFile(
    val name: String,
    val bytes: Long,
    val sha256: String,
    val remoteFolder: String = "",
    val modelScopeName: String = name,
    val metadata: Map<String, String> = emptyMap(),
) {
    val addition: ByteArray get() = NemoFiles.metadata(metadata)

    /** Size once it is ready for use. */
    val finalBytes: Long get() = bytes + addition.size
}
