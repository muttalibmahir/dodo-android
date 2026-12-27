package com.dodo.agent.inference;

interface IDodoInferenceService {
    void configureModel(String modelId, String kvQuant, int maxContextTokens, String backend);
    String inferActionOpcode(
        String goal,
        String compactHistory,
        String sanitizedTree,
        in byte[] jpegFrame,
        int maxTokens,
        String thermalProfile
    );
    void abortActiveDecode();
    void unloadVisionEncoder();
    void clearNonPinnedKvCache();
    void unloadAllWeights();
    String getLoadedModelId();
}
