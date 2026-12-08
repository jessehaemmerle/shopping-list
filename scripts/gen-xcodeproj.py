#!/usr/bin/env python3
"""Writes ios/Einkauf.xcodeproj (objectVersion 77, synchronized folders).

The project is generated so it stays reviewable: source files are picked
up from the folders by Xcode 16+, only targets and settings live here.
Run: python3 scripts/gen-xcodeproj.py
"""
import hashlib
import os

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "ios")


def oid(name):
    return hashlib.sha1(name.encode()).hexdigest()[:24].upper()


def q(v):
    if v == "" or any(c in v for c in ' -$/()=+:;,"@<>*') or not v.replace("_", "").replace(".", "").isalnum():
        return '"' + v.replace("\\", "\\\\").replace('"', '\\"') + '"'
    return v


def settings(d, indent):
    pad = "\t" * indent
    out = []
    for k in sorted(d):
        v = d[k]
        if isinstance(v, list):
            items = "".join(f"{pad}\t{q(x)},\n" for x in v)
            out.append(f"{pad}{k} = (\n{items}{pad});\n")
        else:
            out.append(f"{pad}{k} = {q(str(v))};\n")
    return "".join(out)


TARGETS = {
    "Einkauf": dict(type="com.apple.product-type.application", product="Einkauf.app", ftype="wrapper.application", folder="Einkauf"),
    "EinkaufWidget": dict(type="com.apple.product-type.app-extension", product="EinkaufWidget.appex", ftype='"wrapper.app-extension"', folder="EinkaufWidget"),
    "EinkaufTests": dict(type="com.apple.product-type.bundle.unit-test", product="EinkaufTests.xctest", ftype="wrapper.cfbundle", folder="EinkaufTests"),
    "EinkaufUITests": dict(type="com.apple.product-type.bundle.ui-testing", product="EinkaufUITests.xctest", ftype="wrapper.cfbundle", folder="EinkaufUITests"),
}

COMMON = {
    "ALWAYS_SEARCH_USER_PATHS": "NO",
    "ASSETCATALOG_COMPILER_GENERATE_SWIFT_ASSET_SYMBOL_EXTENSIONS": "YES",
    "CLANG_ENABLE_MODULES": "YES",
    "CLANG_ENABLE_OBJC_ARC": "YES",
    "COPY_PHASE_STRIP": "NO",
    "ENABLE_STRICT_OBJC_MSGSEND": "YES",
    "ENABLE_USER_SCRIPT_SANDBOXING": "YES",
    "GCC_NO_COMMON_BLOCKS": "YES",
    "IPHONEOS_DEPLOYMENT_TARGET": "16.0",
    "LOCALIZATION_PREFERS_STRING_CATALOGS": "YES",
    "SDKROOT": "iphoneos",
    "STRING_CATALOG_GENERATE_SYMBOLS": "NO",
    "SWIFT_EMIT_LOC_STRINGS": "YES",
    "SWIFT_VERSION": "6.0",
    "TARGETED_DEVICE_FAMILY": "1",
    "MARKETING_VERSION": "1.0",
    "CURRENT_PROJECT_VERSION": "1",
    # Set your team in Xcode or via xcconfig; never commit signing material (docs/SETUP.md).
    "DEVELOPMENT_TEAM": "",
    "CODE_SIGN_STYLE": "Automatic",
}
DEBUG = dict(COMMON, **{
    "DEBUG_INFORMATION_FORMAT": "dwarf",
    "ENABLE_TESTABILITY": "YES",
    "GCC_OPTIMIZATION_LEVEL": "0",
    "ONLY_ACTIVE_ARCH": "YES",
    "SWIFT_ACTIVE_COMPILATION_CONDITIONS": "DEBUG $(inherited)",
    "SWIFT_OPTIMIZATION_LEVEL": "-Onone",
    "EINKAUF_API_URL": "http://localhost:3000",
})
RELEASE = dict(COMMON, **{
    "DEBUG_INFORMATION_FORMAT": "dwarf-with-dsym",
    "SWIFT_COMPILATION_MODE": "wholemodule",
    "VALIDATE_PRODUCT": "YES",
    "EINKAUF_API_URL": "https://einkauf.example.at",
})

TARGET_SETTINGS = {
    "Einkauf": {
        "ASSETCATALOG_COMPILER_APPICON_NAME": "AppIcon",
        "ASSETCATALOG_COMPILER_GLOBAL_ACCENT_COLOR_NAME": "AccentColor",
        "CODE_SIGN_ENTITLEMENTS": "Config/Einkauf.entitlements",
        "INFOPLIST_FILE": "Config/Einkauf-Info.plist",
        "LD_RUNPATH_SEARCH_PATHS": ["$(inherited)", "@executable_path/Frameworks"],
        "PRODUCT_BUNDLE_IDENTIFIER": "at.example.einkauf",
        "PRODUCT_NAME": "$(TARGET_NAME)",
    },
    "EinkaufWidget": {
        "ASSETCATALOG_COMPILER_GLOBAL_ACCENT_COLOR_NAME": "AccentColor",
        "CODE_SIGN_ENTITLEMENTS": "Config/EinkaufWidget.entitlements",
        "INFOPLIST_FILE": "Config/EinkaufWidget-Info.plist",
        "LD_RUNPATH_SEARCH_PATHS": ["$(inherited)", "@executable_path/Frameworks", "@executable_path/../../Frameworks"],
        "PRODUCT_BUNDLE_IDENTIFIER": "at.example.einkauf.widget",
        "PRODUCT_NAME": "$(TARGET_NAME)",
        "SKIP_INSTALL": "YES",
    },
    "EinkaufTests": {
        "BUNDLE_LOADER": "$(TEST_HOST)",
        "GENERATE_INFOPLIST_FILE": "YES",
        "PRODUCT_BUNDLE_IDENTIFIER": "at.example.einkauf.tests",
        "PRODUCT_NAME": "$(TARGET_NAME)",
        "TEST_HOST": "$(BUILT_PRODUCTS_DIR)/Einkauf.app/$(BUNDLE_EXECUTABLE_FOLDER_PATH)/Einkauf",
    },
    "EinkaufUITests": {
        "GENERATE_INFOPLIST_FILE": "YES",
        "PRODUCT_BUNDLE_IDENTIFIER": "at.example.einkauf.uitests",
        "PRODUCT_NAME": "$(TARGET_NAME)",
        "TEST_TARGET_NAME": "Einkauf",
    },
}

PACKAGES = {"EinkaufCore": "Packages/EinkaufCore", "EinkaufData": "Packages/EinkaufData"}
# Hosted tests see the package modules through the app; linking them twice
# would load two copies of each type.
PACKAGE_PRODUCTS = {"Einkauf": ["EinkaufCore", "EinkaufData"]}


def main():
    o = []
    P = oid("project")
    main_group = oid("group.main")
    products_group = oid("group.products")
    config_group = oid("group.config")

    def sec(name):
        o.append(f"\n/* Begin {name} section */\n")

    def end(name):
        o.append(f"/* End {name} section */\n")

    # Build files
    sec("PBXBuildFile")
    for t, prods in PACKAGE_PRODUCTS.items():
        for p in prods:
            o.append(f"\t\t{oid(f'bf.{t}.{p}')} /* {p} in Frameworks */ = {{isa = PBXBuildFile; productRef = {oid(f'dep.{t}.{p}')} /* {p} */; }};\n")
    o.append(f"\t\t{oid('bf.embed.widget')} /* EinkaufWidget.appex in Embed Foundation Extensions */ = {{isa = PBXBuildFile; fileRef = {oid('product.EinkaufWidget')} /* EinkaufWidget.appex */; settings = {{ATTRIBUTES = (RemoveHeadersOnCopy, ); }}; }};\n")
    end("PBXBuildFile")

    sec("PBXContainerItemProxy")
    for name, target in [("widget", "EinkaufWidget"), ("tests", "Einkauf"), ("uitests", "Einkauf")]:
        o.append(f"\t\t{oid('proxy.' + name)} /* PBXContainerItemProxy */ = {{\n\t\t\tisa = PBXContainerItemProxy;\n\t\t\tcontainerPortal = {P} /* Project object */;\n\t\t\tproxyType = 1;\n\t\t\tremoteGlobalIDString = {oid('target.' + target)};\n\t\t\tremoteInfo = {target};\n\t\t}};\n")
    end("PBXContainerItemProxy")

    sec("PBXCopyFilesBuildPhase")
    o.append(f"\t\t{oid('phase.embed')} /* Embed Foundation Extensions */ = {{\n\t\t\tisa = PBXCopyFilesBuildPhase;\n\t\t\tbuildActionMask = 2147483647;\n\t\t\tdstPath = \"\";\n\t\t\tdstSubfolderSpec = 13;\n\t\t\tfiles = (\n\t\t\t\t{oid('bf.embed.widget')} /* EinkaufWidget.appex in Embed Foundation Extensions */,\n\t\t\t);\n\t\t\tname = \"Embed Foundation Extensions\";\n\t\t\trunOnlyForDeploymentPostprocessing = 0;\n\t\t}};\n")
    end("PBXCopyFilesBuildPhase")

    sec("PBXFileReference")
    for t, d in TARGETS.items():
        o.append(f"\t\t{oid('product.' + t)} /* {d['product']} */ = {{isa = PBXFileReference; explicitFileType = {d['ftype']}; includeInIndex = 0; path = {d['product']}; sourceTree = BUILT_PRODUCTS_DIR; }};\n")
    for f in ["Einkauf-Info.plist", "EinkaufWidget-Info.plist", "Einkauf.entitlements", "EinkaufWidget.entitlements"]:
        kind = "text.plist.xml" if f.endswith(".plist") else "text.plist.entitlements"
        o.append(f"\t\t{oid('file.' + f)} /* {f} */ = {{isa = PBXFileReference; lastKnownFileType = {kind}; path = {q(f)}; sourceTree = \"<group>\"; }};\n")
    end("PBXFileReference")

    sec("PBXFileSystemSynchronizedRootGroup")
    for t, d in TARGETS.items():
        o.append(f"\t\t{oid('sync.' + t)} /* {d['folder']} */ = {{\n\t\t\tisa = PBXFileSystemSynchronizedRootGroup;\n\t\t\tpath = {d['folder']};\n\t\t\tsourceTree = \"<group>\";\n\t\t}};\n")
    end("PBXFileSystemSynchronizedRootGroup")

    sec("PBXFrameworksBuildPhase")
    for t in TARGETS:
        files = "".join(f"\t\t\t\t{oid(f'bf.{t}.{p}')} /* {p} in Frameworks */,\n" for p in PACKAGE_PRODUCTS.get(t, []))
        o.append(f"\t\t{oid('phase.frameworks.' + t)} /* Frameworks */ = {{\n\t\t\tisa = PBXFrameworksBuildPhase;\n\t\t\tbuildActionMask = 2147483647;\n\t\t\tfiles = (\n{files}\t\t\t);\n\t\t\trunOnlyForDeploymentPostprocessing = 0;\n\t\t}};\n")
    end("PBXFrameworksBuildPhase")

    sec("PBXGroup")
    children = "".join(f"\t\t\t\t{oid('sync.' + t)} /* {d['folder']} */,\n" for t, d in TARGETS.items())
    o.append(f"\t\t{main_group} = {{\n\t\t\tisa = PBXGroup;\n\t\t\tchildren = (\n{children}\t\t\t\t{config_group} /* Config */,\n\t\t\t\t{products_group} /* Products */,\n\t\t\t);\n\t\t\tsourceTree = \"<group>\";\n\t\t}};\n")
    cfiles = "".join(f"\t\t\t\t{oid('file.' + f)} /* {f} */,\n" for f in ["Einkauf-Info.plist", "EinkaufWidget-Info.plist", "Einkauf.entitlements", "EinkaufWidget.entitlements"])
    o.append(f"\t\t{config_group} /* Config */ = {{\n\t\t\tisa = PBXGroup;\n\t\t\tchildren = (\n{cfiles}\t\t\t);\n\t\t\tpath = Config;\n\t\t\tsourceTree = \"<group>\";\n\t\t}};\n")
    pfiles = "".join(f"\t\t\t\t{oid('product.' + t)} /* {d['product']} */,\n" for t, d in TARGETS.items())
    o.append(f"\t\t{products_group} /* Products */ = {{\n\t\t\tisa = PBXGroup;\n\t\t\tchildren = (\n{pfiles}\t\t\t);\n\t\t\tname = Products;\n\t\t\tsourceTree = \"<group>\";\n\t\t}};\n")
    end("PBXGroup")

    sec("PBXNativeTarget")
    deps = {"Einkauf": ["widget"], "EinkaufTests": ["tests"], "EinkaufUITests": ["uitests"], "EinkaufWidget": []}
    for t, d in TARGETS.items():
        phases = [f"{oid('phase.sources.' + t)} /* Sources */", f"{oid('phase.frameworks.' + t)} /* Frameworks */", f"{oid('phase.resources.' + t)} /* Resources */"]
        if t == "Einkauf":
            phases.append(f"{oid('phase.embed')} /* Embed Foundation Extensions */")
        ph = "".join(f"\t\t\t\t{x},\n" for x in phases)
        dp = "".join(f"\t\t\t\t{oid('dep.target.' + x)} /* PBXTargetDependency */,\n" for x in deps[t])
        pk = "".join(f"\t\t\t\t{oid(f'dep.{t}.{p}')} /* {p} */,\n" for p in PACKAGE_PRODUCTS.get(t, []))
        o.append(
            f"\t\t{oid('target.' + t)} /* {t} */ = {{\n\t\t\tisa = PBXNativeTarget;\n"
            f"\t\t\tbuildConfigurationList = {oid('cfglist.' + t)} /* Build configuration list for PBXNativeTarget \"{t}\" */;\n"
            f"\t\t\tbuildPhases = (\n{ph}\t\t\t);\n\t\t\tbuildRules = (\n\t\t\t);\n\t\t\tdependencies = (\n{dp}\t\t\t);\n"
            f"\t\t\tfileSystemSynchronizedGroups = (\n\t\t\t\t{oid('sync.' + t)} /* {d['folder']} */,\n\t\t\t);\n"
            f"\t\t\tname = {t};\n\t\t\tpackageProductDependencies = (\n{pk}\t\t\t);\n"
            f"\t\t\tproductName = {t};\n\t\t\tproductReference = {oid('product.' + t)} /* {d['product']} */;\n"
            f"\t\t\tproductType = \"{d['type']}\";\n\t\t}};\n"
        )
    end("PBXNativeTarget")

    sec("PBXProject")
    tattrs = "".join(
        f"\t\t\t\t\t{oid('target.' + t)} = {{\n\t\t\t\t\t\tCreatedOnToolsVersion = 16.0;\n" + (f"\t\t\t\t\t\tTestTargetID = {oid('target.Einkauf')};\n" if "Tests" in t else "") + "\t\t\t\t\t};\n"
        for t in TARGETS
    )
    pkgrefs = "".join(f"\t\t\t\t{oid('pkg.' + n)} /* XCLocalSwiftPackageReference \"{p}\" */,\n" for n, p in PACKAGES.items())
    tlist = "".join(f"\t\t\t\t{oid('target.' + t)} /* {t} */,\n" for t in TARGETS)
    o.append(
        f"\t\t{P} /* Project object */ = {{\n\t\t\tisa = PBXProject;\n\t\t\tattributes = {{\n\t\t\t\tBuildIndependentTargetsInParallel = 1;\n"
        f"\t\t\t\tLastSwiftUpdateCheck = 1600;\n\t\t\t\tLastUpgradeCheck = 1600;\n\t\t\t\tTargetAttributes = {{\n{tattrs}\t\t\t\t}};\n\t\t\t}};\n"
        f"\t\t\tbuildConfigurationList = {oid('cfglist.project')} /* Build configuration list for PBXProject \"Einkauf\" */;\n"
        f"\t\t\tdevelopmentRegion = de;\n\t\t\thasScannedForEncodings = 0;\n\t\t\tknownRegions = (\n\t\t\t\tde,\n\t\t\t\ten,\n\t\t\t\tBase,\n\t\t\t);\n"
        f"\t\t\tmainGroup = {main_group};\n\t\t\tminimizedProjectReferenceProxies = 1;\n\t\t\tpackageReferences = (\n{pkgrefs}\t\t\t);\n"
        f"\t\t\tpreferredProjectObjectVersion = 77;\n\t\t\tproductRefGroup = {products_group} /* Products */;\n\t\t\tprojectDirPath = \"\";\n\t\t\tprojectRoot = \"\";\n"
        f"\t\t\ttargets = (\n{tlist}\t\t\t);\n\t\t}};\n"
    )
    end("PBXProject")

    for kind in ["Resources", "Sources"]:
        sec(f"PBX{kind}BuildPhase")
        for t in TARGETS:
            o.append(f"\t\t{oid(f'phase.{kind.lower()}.{t}')} /* {kind} */ = {{\n\t\t\tisa = PBX{kind}BuildPhase;\n\t\t\tbuildActionMask = 2147483647;\n\t\t\tfiles = (\n\t\t\t);\n\t\t\trunOnlyForDeploymentPostprocessing = 0;\n\t\t}};\n")
        end(f"PBX{kind}BuildPhase")

    sec("PBXTargetDependency")
    for name, target in [("widget", "EinkaufWidget"), ("tests", "Einkauf"), ("uitests", "Einkauf")]:
        o.append(f"\t\t{oid('dep.target.' + name)} /* PBXTargetDependency */ = {{\n\t\t\tisa = PBXTargetDependency;\n\t\t\ttarget = {oid('target.' + target)} /* {target} */;\n\t\t\ttargetProxy = {oid('proxy.' + name)} /* PBXContainerItemProxy */;\n\t\t}};\n")
    end("PBXTargetDependency")

    sec("XCBuildConfiguration")
    for cfg, base in [("Debug", DEBUG), ("Release", RELEASE)]:
        o.append(f"\t\t{oid(f'cfg.project.{cfg}')} /* {cfg} */ = {{\n\t\t\tisa = XCBuildConfiguration;\n\t\t\tbuildSettings = {{\n{settings(base, 4)}\t\t\t}};\n\t\t\tname = {cfg};\n\t\t}};\n")
        for t in TARGETS:
            o.append(f"\t\t{oid(f'cfg.{t}.{cfg}')} /* {cfg} */ = {{\n\t\t\tisa = XCBuildConfiguration;\n\t\t\tbuildSettings = {{\n{settings(TARGET_SETTINGS[t], 4)}\t\t\t}};\n\t\t\tname = {cfg};\n\t\t}};\n")
    end("XCBuildConfiguration")

    sec("XCConfigurationList")
    for owner, label in [("project", 'PBXProject "Einkauf"')] + [(t, f'PBXNativeTarget "{t}"') for t in TARGETS]:
        o.append(
            f"\t\t{oid('cfglist.' + owner)} /* Build configuration list for {label} */ = {{\n\t\t\tisa = XCConfigurationList;\n\t\t\tbuildConfigurations = (\n"
            f"\t\t\t\t{oid(f'cfg.{owner}.Debug')} /* Debug */,\n\t\t\t\t{oid(f'cfg.{owner}.Release')} /* Release */,\n\t\t\t);\n"
            f"\t\t\tdefaultConfigurationIsVisible = 0;\n\t\t\tdefaultConfigurationName = Release;\n\t\t}};\n"
        )
    end("XCConfigurationList")

    sec("XCLocalSwiftPackageReference")
    for n, p in PACKAGES.items():
        o.append(f"\t\t{oid('pkg.' + n)} /* XCLocalSwiftPackageReference \"{p}\" */ = {{\n\t\t\tisa = XCLocalSwiftPackageReference;\n\t\t\trelativePath = {p};\n\t\t}};\n")
    end("XCLocalSwiftPackageReference")

    sec("XCSwiftPackageProductDependency")
    for t, prods in PACKAGE_PRODUCTS.items():
        for p in prods:
            o.append(f"\t\t{oid(f'dep.{t}.{p}')} /* {p} */ = {{\n\t\t\tisa = XCSwiftPackageProductDependency;\n\t\t\tpackage = {oid('pkg.' + p)} /* XCLocalSwiftPackageReference \"{PACKAGES[p]}\" */;\n\t\t\tproductName = {p};\n\t\t}};\n")
    end("XCSwiftPackageProductDependency")

    text = "// !$*UTF8*$!\n{\n\tarchiveVersion = 1;\n\tclasses = {\n\t};\n\tobjectVersion = 77;\n\tobjects = {\n" + "".join(o) + f"\t}};\n\trootObject = {P} /* Project object */;\n}}\n"
    proj = os.path.join(ROOT, "Einkauf.xcodeproj")
    os.makedirs(os.path.join(proj, "xcshareddata", "xcschemes"), exist_ok=True)
    with open(os.path.join(proj, "project.pbxproj"), "w") as f:
        f.write(text)
    with open(os.path.join(proj, "xcshareddata", "xcschemes", "Einkauf.xcscheme"), "w") as f:
        f.write(scheme())


def ref(t, product):
    return (f'<BuildableReference BuildableIdentifier = "primary" BlueprintIdentifier = "{oid("target." + t)}" '
            f'BuildableName = "{product}" BlueprintName = "{t}" ReferencedContainer = "container:Einkauf.xcodeproj"></BuildableReference>')


def scheme():
    app = ref("Einkauf", "Einkauf.app")
    tests = "".join(
        f'\n         <TestableReference skipped = "NO">\n            {ref(t, t + ".xctest")}\n         </TestableReference>'
        for t in ["EinkaufTests", "EinkaufUITests"]
    )
    return f'''<?xml version="1.0" encoding="UTF-8"?>
<Scheme LastUpgradeVersion = "1600" version = "1.7">
   <BuildAction parallelizeBuildables = "YES" buildImplicitDependencies = "YES">
      <BuildActionEntries>
         <BuildActionEntry buildForTesting = "YES" buildForRunning = "YES" buildForProfiling = "YES" buildForArchiving = "YES" buildForAnalyzing = "YES">
            {app}
         </BuildActionEntry>
      </BuildActionEntries>
   </BuildAction>
   <TestAction buildConfiguration = "Debug" selectedDebuggerIdentifier = "Xcode.DebuggerFoundation.Debugger.LLDB" selectedLauncherIdentifier = "Xcode.DebuggerFoundation.Launcher.LLDB" shouldUseLaunchSchemeArgsEnv = "YES">
      <Testables>{tests}
      </Testables>
   </TestAction>
   <LaunchAction buildConfiguration = "Debug" selectedDebuggerIdentifier = "Xcode.DebuggerFoundation.Debugger.LLDB" selectedLauncherIdentifier = "Xcode.DebuggerFoundation.Launcher.LLDB" launchStyle = "0" useCustomWorkingDirectory = "NO" ignoresPersistentStateOnLaunch = "NO" debugDocumentVersioning = "YES" debugServiceExtension = "internal" allowLocationSimulation = "YES">
      <BuildableProductRunnable runnableDebuggingMode = "0">
         {app}
      </BuildableProductRunnable>
   </LaunchAction>
   <ProfileAction buildConfiguration = "Release" shouldUseLaunchSchemeArgsEnv = "YES" savedToolIdentifier = "" useCustomWorkingDirectory = "NO" debugDocumentVersioning = "YES">
      <BuildableProductRunnable runnableDebuggingMode = "0">
         {app}
      </BuildableProductRunnable>
   </ProfileAction>
   <AnalyzeAction buildConfiguration = "Debug"></AnalyzeAction>
   <ArchiveAction buildConfiguration = "Release" revealArchiveInOrganizer = "YES"></ArchiveAction>
</Scheme>
'''


if __name__ == "__main__":
    main()
