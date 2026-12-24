# Room 和 Compose 自带混淆规则，这里暂不需要额外配置。

# 识别引擎的本地库按类名和字段名回调 Java，不能改名或删掉。
-keep class ai.onnxruntime.** { *; }
