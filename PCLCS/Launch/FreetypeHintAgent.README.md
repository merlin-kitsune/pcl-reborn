# FreeTypeHintAgent

运行时补丁，用于在 Minecraft 使用 lwjgl-freetype 时强制 `FT_LOAD_NO_HINTING`。

## 为什么需要

2026-11 公布的 Minecraft2Shell 类漏洞利用 TrueType 字体的 hinting 字节码在
`FreeType` 原生库中执行越界写。早期的官方 lwjgl-freetype 构建不包含修复；
Mojang 后续发布的 `3.4.3-mojang-2.15.0`（以及 32 位使用的
`3.4.1-mojang-2.15.0.3`）已包含修复。

启动器现在把 1.21.11 及更低版本兜底到上述 2.15.0 构建；26.x 正式版的官方
JSON 已使用 2.15.0 修复构建（26.1/26.1.2 为 `3.4.1-mojang-2.15.0.3`，
26.3 起为 `3.4.3-mojang-2.15.0`），不再执行改写。本 agent 仍保留为运行时
第一层防护：即使原生库没有按预期替换，也会强制关闭字体 hinting。

## 补丁行为

在 `org.lwjgl.util.freetype.FreeType` 的 `FT_Load_Glyph` / `FT_Load_Char`
入口给 flags 强制加上 `FT_LOAD_NO_HINTING`（2），同时覆盖
`nFT_Load_Glyph` / `nFT_Load_Char`。字体自带的 TrueType 字节码不会执行，
攻击链在进入解释器前被切断。

补丁必须命中 4 个加载方法；若变换失败会直接终止游戏 JVM，不会静默放行未受
保护的 FreeType。未来 lwjgl-freetype 若调整方法签名，需同步更新 flagLocal 与
期望方法数，否则会按 fail-closed 处理。

代价是小字号文字会略微变柔；这是有意的安全取舍。

## 结构：外层 loader + 嵌套补丁 JAR

Fabric 0.20.1 在 `Knot.<clinit>` 中调用
`LoaderUtil.verifyClasspath`，发现类路径上出现两份
`org.objectweb.asm.ClassReader` 就会抛
`duplicate ASM classes found on classpath` 并终止启动。因此 ASM 不能放在
agent 外层 JAR 的顶层。

当前拆分为两个源码文件：

- `PCLCS/Launch/FreetypeHintAgent.java`：外层 `premain`，不引用 ASM。它从
  自身 JAR 的 `META-INF/freetype-asm.jar` 读取嵌套 JAR，释放到临时文件，
  用 parent 为 null 的 `URLClassLoader` 加载 `pcl.freetype.AgentImpl`，
  再反射调用 `install(Instrumentation)`。
- `PCLCS/Launch/AgentImpl.java`：实际补丁实现，依赖 ASM 9.x。

外层 JAR 的顶层只应出现 `META-INF/MANIFEST.MF`、
`META-INF/freetype-asm.jar` 和 `pcl/freetype/FreetypeHintAgent.class`；
ASM 与 `AgentImpl` 都在嵌套 JAR 内。

## 构建

需要 JDK 9+（用 `--release 8` 生成 Java 8 字节码）和 ASM 9.x；`asm-9.7.1.jar` 需从 ASM 官网下载并放在仓库根目录。不要将 `org/objectweb/asm` 解压到外层 JAR 顶层。

```bash
# 1. 编译补丁实现，并把 ASM 一并解压到 build/impl
javac --release 8 -cp asm-9.7.1.jar -d build/impl PCLCS/Launch/AgentImpl.java
(cd build/impl && jar xf ../../asm-9.7.1.jar org/objectweb/asm)
test -f build/impl/org/objectweb/asm/ClassReader.class

# 2. 编译外层 loader（不引用 ASM）
javac --release 8 -d build/outer PCLCS/Launch/FreetypeHintAgent.java

# 3. 把 AgentImpl 与 ASM 打成嵌套 JAR；ASM 必须包含在内
jar cf build/META-INF/freetype-asm.jar -C build/impl .

# 4. 打外层 JAR；manifest 至少包含 Premain-Class
jar cfm FreetypeHintAgent.jar manifest.txt -C build/outer . -C build META-INF/freetype-asm.jar
```

`manifest.txt` 必须包含：

```
Premain-Class: pcl.freetype.FreetypeHintAgent
```

构建后自检：

```bash
# 不应输出任何 org/objectweb/asm/ 条目
jar tf FreetypeHintAgent.jar | grep '^org/objectweb/asm/' || true

# 应存在嵌套 JAR，且嵌套 JAR 内必须包含 ASM
jar tf FreetypeHintAgent.jar | grep 'META-INF/freetype-asm.jar'
jar tf build/META-INF/freetype-asm.jar | grep '^org/objectweb/asm/ClassReader.class'
```

产物同时放在：

- `PCLCS/Launch/FreetypeHintAgent.jar`（PCLCS 内嵌资源，运行时由
  `LaunchUtils.ExtractPatch` 释放；目标文件 hash 不同时覆盖）
- `Plain Craft Launcher 2/Resources/FreetypeHintAgent.jar`（随启动器分发的副本）

## 测试

`AgentImpl` 内的 `patch(byte[])` 可对
`org/lwjgl/util/freetype/FreeType.class` 做变换，再用 `javap -c` 确认
`FT_Load_Glyph` 开头出现 `iload_2 / iconst_2 / ior / istore_2`。
用 `-javaagent:FreetypeHintAgent.jar -version` 启动 JVM 时就会打印
`[PCL] FreeType hinting guard active`；不必等到加载 `FreeType` 类。

回归时至少检查：

1. `jar tf` 中外层没有 `org/objectweb/asm/`；
2. Fabric 0.20.1 的 `verifyClasspath` 不再报 duplicate ASM；
3. 受保护版本启动时能看到 guard active，且字体加载正常。
