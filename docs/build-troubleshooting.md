# 原生构建排障记录

这一份记的是 `Build debug APK` 里 native 编译（CMake + ninja）踩过的坑。
每一条都写清「症状 → 根因 → 改法」，避免以后照着报错猜。

---

## glog 链接宿主 libunwind，aarch64 链接失败

**症状**

`assembleDebug` 在 `build_grammar` / `build_predict` 两个可执行文件的链接阶段失败：

```
ld.lld: error: .../toolchains/llvm/prebuilt/linux-x86_64/lib/libunwind.so
                 is incompatible with aarch64linux
clang++: error: linker command failed with exit code 1
ninja: build stopped: subcommand failed.
```

注意路径里是 `linux-x86_64`——这是**宿主工具链**的目录，不是 aarch64 的 sysroot。

**根因**

`librime/deps/glog/CMakeLists.txt` 用这行声明开关：

```cmake
set (WITH_UNWIND libunwind CACHE STRING "unwind driver")
```

而 `app/src/main/jni/CMakeLists.txt` 在 `add_subdirectory` 之前写的是：

```cmake
option(WITH_UNWIND "Enable libunwind support" OFF)   # 建出来的是 BOOL 类型
```

`option()` 建的是 **BOOL** 缓存项，glog 声明的是 **STRING**。CMake 遇到同名但类型不同的
缓存项时**不会沿用已有值**，直接用 glog 那行的默认值 `libunwind` 覆盖掉，所以这个
`OFF` 从来没生效过。

于是 `find_package(Unwind)` 正常走，`find_library(Unwind_LIBRARY NAMES unwind)` 在交叉
编译时也能命中宿主工具链目录里的 `libunwind.so`（它确实存在），glog 把它链接进来并
写进静态库 `libglogd.a` 的链接依赖：

```cmake
target_link_libraries (glog PRIVATE unwind::unwind)
set (glog_libraries_options_for_static_linking "... -lunwind")
```

最后 aarch64 的可执行文件拿到一个 x86_64 的 `.so`，链接器直接拒绝。

**为什么把工具目标排除出默认构建修不好**

`EXCLUDE_FROM_ALL` 只影响目标**是否在默认构建里**。但 `build_grammar` / `build_predict`
本身仍被显式链接（它们就在 ninja 的构建图里），而 glog 已经把 `libunwind.so` 塞进了
链接行——所以报错照旧。这条弯路走过一次，有用的一点是：它证明了问题不在「这两个
工具该不该编」，而在 glog 自己的依赖。

**改法**

用 glog 认的三态字符串，并保持类型一致、强制覆盖：

```cmake
set(WITH_UNWIND none CACHE STRING "unwind driver" FORCE)
```

`none` 会让 glog 执行 `set(CMAKE_DISABLE_FIND_PACKAGE_Unwind ON)`，
`find_package(Unwind)` 直接跳过，`Unwind_FOUND` 为假，`unwind::unwind` 不会被链接。

**验证方式**

改完重新配置后，检查生成的 ninja 文件里还有没有这个词：

```powershell
Get-ChildItem app\.cxx -Recurse -Filter build.ninja |
  ForEach-Object { "$($_.FullName): " + (Select-String -Path $_.FullName -Pattern 'libunwind').Count }
```

期望四个 ABI 全部为 `0`。之后 `:app:assembleDebug` 应产出四份 debug APK。

---

## 本地复现构建的最小步骤

CI 用的 NDK 是 **28.0.13004108**（不是最新的 30.x），本机若装了同一个版本就能一比一复现。

```powershell
cd D:\ai\work\Azusa
$env:JAVA_HOME='C:\Program Files\Eclipse Adoptium\jdk-17.0.17.10-hotspot'
$env:ANDROID_HOME='D:\Android\Sdk'; $env:ANDROID_SDK_ROOT='D:\Android\Sdk'
# local.properties 里写 sdk.dir=D:\\Android\\Sdk，该文件已被 .gitignore 忽略
.\gradlew.bat :app:assembleDebug --stacktrace
```

推之前最好把 CI 同样会跑的两步先在本地过一遍，省一轮往返：

```powershell
.\gradlew.bat spotlessCheck :app:testDebugUnitTest
```
