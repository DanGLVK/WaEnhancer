package com.wmods.wppenhacer

import android.annotation.SuppressLint
import android.app.Application
import android.app.Instrumentation
import com.highcapable.kavaref.KavaRef.Companion.resolve
import com.highcapable.yukihookapi.YukiHook
import com.highcapable.yukihookapi.annotation.xposed.YukiHookLibXposedEntry
import com.highcapable.yukihookapi.extension.kavaref.hookAll
import com.highcapable.yukihookapi.hook.factory.encase
import com.highcapable.yukihookapi.hook.factory.injectModuleResources
import com.highcapable.yukihookapi.hook.xposed.YukiHookXposedModule
import com.wmods.wppenhacer.xposed.AntiUpdater
import com.wmods.wppenhacer.xposed.bridge.ScopeHook
import com.wmods.wppenhacer.xposed.core.FeatureLoader
import com.wmods.wppenhacer.xposed.core.patch.GlobalResourceHooker
import com.wmods.wppenhacer.xposed.downgrade.Patch

@YukiHookLibXposedEntry(
    minApiVersion = 101,
    targetApiVersion = 101,
    scope = ["com.whatsapp", "com.whatsapp.w4b", "system"],
    hotReload = YukiHookLibXposedEntry.HotReload.NONE
)
class WppXposed : YukiHookXposedModule {

    override fun onInit() {
        YukiHook.configure {
            logging { tag = "VectorModuleManager" }
            dataChannel = true
        }
    }

    @SuppressLint("WorldReadableFiles")
    override fun onHook() = encase {

        loadSystem(Patch)
        loadSystem(ScopeHook)
        loadApp(hooker = AntiUpdater)

        loadApp(FeatureLoader.PACKAGE_WPP, FeatureLoader.PACKAGE_BUSINESS) {
            if (packageName == FeatureLoader.PACKAGE_WPP && !App.isOriginalPackage) return@loadApp

            withProcess(mainProcessName) {
                loadHooker(GlobalResourceHooker())

                Instrumentation::class.resolve().method {
                    name = "callApplicationOnCreate"
                    parameters(Application::class)
                }.hookAll {
                    before {
                        val application = args[0] as Application
                        application.injectModuleResources()
                        loadHooker(FeatureLoader)
                        FeatureLoader.start(
                            hostClassLoader!!,
                            application,
                            appInfo.sourceDir!!)
                    }
                }
            }
        }
    }
}
