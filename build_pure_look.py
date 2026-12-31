#!/usr/bin/env python3
"""Reproducible builder for Pure Look (minimal-permission, ad-free AIR-Look 3.0)."""

import argparse
import fnmatch
import hashlib
import json
import os
import re
import shutil
import struct
import subprocess
import sys
import urllib.request
import zipfile
from pathlib import Path

GITHUB_RELEASES = {
    "APKEditor.jar": ("REAndroid/APKEditor", "APKEditor-*.jar"),
    "apktool.jar": ("iBotPeaches/Apktool", "apktool_*.jar"),
    "uber-apk-signer.jar": ("patrickfav/uber-apk-signer", "uber-apk-signer-*.jar"),
}

DIRECT_DOWNLOADS = {
    "baksmali.jar": "https://bitbucket.org/JesusFreke/smali/downloads/baksmali-2.5.2.jar",
    "smali.jar": "https://bitbucket.org/JesusFreke/smali/downloads/smali-2.5.2.jar",
}

UNUSED_SOS = [
    "libapminsighta.so",
    "libapminsightb.so",
    "libapplovin-native-crash-reporter.so",
    "libbuffer_pgl.so",
    "libfile_lock_pgl.so",
    "libnms.so",
    "libpglarmor.so",
    "libsls_producer.so",
    "libtt_ugen_layout.so",
    "libunitycoherencenative.so",
    "libverbanr.so",
]

AD_ASSETS = [
    "audience_network",
    "ad-viewer",
    "template",
    "dexopt",
    "aps-mraid.js",
    "aps_mobile_client_config.json",
    "dtb-m.js",
    "mbridge_download_dialog_view.xml",
    "omsdk-v1.js",
    "rv_binddatas.xml",
]

AD_UNKNOWN_PATTERNS = [
    "ads-mobile-sdk.properties",
    "play-services-*.properties",
    "user-messaging-platform.properties",
    "hsdp.properties",
    "stamp-cert-sha256",
]


def run_cmd(cmd: list[str], cwd: Path | None = None) -> None:
    print(f"+ {' '.join(cmd)}", flush=True)
    subprocess.run(cmd, cwd=str(cwd) if cwd else None, check=True)


def download_file(url: str, dest: Path) -> None:
    print(f"Downloading {url} -> {dest}", flush=True)
    req = urllib.request.Request(url, headers={"User-Agent": "PureLookBuilder/1.0"})
    with urllib.request.urlopen(req, timeout=120) as resp, open(dest, "wb") as out:
        shutil.copyfileobj(resp, out)


def ensure_tools(tools_dir: Path) -> dict[str, Path]:
    tools_dir.mkdir(parents=True, exist_ok=True)
    paths: dict[str, Path] = {}

    for jar_name, (repo, pattern) in GITHUB_RELEASES.items():
        jar_path = tools_dir / jar_name
        if not jar_path.exists():
            api_url = f"https://api.github.com/repos/{repo}/releases/latest"
            req = urllib.request.Request(api_url, headers={"User-Agent": "PureLookBuilder/1.0"})
            with urllib.request.urlopen(req, timeout=60) as resp:
                rel = json.loads(resp.read().decode("utf-8"))
            asset = next(
                (a for a in rel.get("assets", []) if fnmatch.fnmatch(a["name"], pattern)),
                None,
            )
            if not asset:
                raise RuntimeError(f"Could not find asset matching {pattern} in {repo}")
            download_file(asset["browser_download_url"], jar_path)
        paths[jar_name] = jar_path

    for jar_name, url in DIRECT_DOWNLOADS.items():
        jar_path = tools_dir / jar_name
        if not jar_path.exists():
            download_file(url, jar_path)
        paths[jar_name] = jar_path

    return paths


def replace_method(smali_text: str, signature_prefix: str, new_method_block: str, label: str) -> str:
    pattern = re.compile(
        rf"^{re.escape(signature_prefix)}\n.*?^\.end method$",
        flags=re.MULTILINE | re.DOTALL,
    )
    updated, count = pattern.subn(new_method_block.strip(), smali_text, count=1)
    if count != 1:
        raise RuntimeError(f"Expected 1 match for {label} ({signature_prefix}), got {count}")
    return updated


def replace_exact(text: str, target: str, replacement: str, label: str) -> str:
    if target not in text:
        raise RuntimeError(f"Expected exact block for {label} not found")
    return text.replace(target, replacement, 1)


def write_clean_manifest(decoded_dir: Path, package_name: str, app_name: str) -> None:
    manifest = f"""<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android" android:compileSdkVersion="36" android:compileSdkVersionCodename="16" package="{package_name}" platformBuildVersionCode="36" platformBuildVersionName="16">
    <uses-permission android:name="android.permission.INTERNET"/>
    <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE"/>
    <uses-permission android:name="android.permission.CHANGE_NETWORK_STATE"/>
    <uses-permission android:name="android.permission.ACCESS_WIFI_STATE"/>
    <application android:allowBackup="false" android:appComponentFactory="androidx.core.app.CoreComponentFactory" android:extractNativeLibs="true" android:hardwareAccelerated="true" android:icon="@drawable/app_icon" android:label="{app_name}" android:name="com.wifiview.config.Apps" android:networkSecurityConfig="@xml/network_config" android:theme="@style/myFullScreenThemt">
        <activity android:exported="true" android:launchMode="standard" android:name="com.wifiview.activity.LoadingActivity" android:screenOrientation="portrait">
            <intent-filter>
                <action android:name="android.intent.action.MAIN"/>
                <category android:name="android.intent.category.LAUNCHER"/>
            </intent-filter>
        </activity>
        <activity android:exported="false" android:launchMode="singleTask" android:name="com.wifiview.activity.HomePagerActivity" android:screenOrientation="portrait" android:theme="@style/myFullScreenThemt1"/>
        <activity android:exported="false" android:launchMode="singleTask" android:name="com.wifiview.activity.MainActivity" android:screenOrientation="portrait" android:theme="@style/AppTheme.NoActionBar"/>
        <activity android:exported="false" android:launchMode="singleTask" android:name="com.wifiview.activity.PlaybackActivity" android:screenOrientation="portrait" android:theme="@style/myFullScreenThemt2"/>
        <activity android:exported="false" android:launchMode="singleTask" android:name="com.wifiview.activity.ImagePagerActivity" android:screenOrientation="portrait" android:theme="@android:style/Theme.Black.NoTitleBar.Fullscreen"/>
        <activity android:exported="false" android:launchMode="singleTask" android:name="com.wifiview.activity.PlayerActivity" android:screenOrientation="portrait" android:theme="@android:style/Theme.Black.NoTitleBar.Fullscreen"/>
        <activity android:exported="false" android:launchMode="singleTask" android:name="com.wifiview.activity.PolicyActivity" android:screenOrientation="portrait" android:theme="@style/myFullScreenThemt1"/>
        <activity android:exported="false" android:launchMode="singleTask" android:name="com.wifiview.activity.NotConnectedActivity" android:screenOrientation="portrait" android:theme="@style/myFullScreenThemt1"/>
        <activity android:exported="false" android:launchMode="singleTask" android:name="com.wifiview.activity.PersonalCenterActivity" android:screenOrientation="portrait" android:theme="@style/myFullScreenThemt2"/>
        <provider android:authorities="{package_name}.FileProvider" android:exported="false" android:grantUriPermissions="true" android:name="androidx.core.content.FileProvider">
            <meta-data android:name="android.support.FILE_PROVIDER_PATHS" android:resource="@xml/file_paths"/>
        </provider>
        <provider android:authorities="{package_name}.com.squareup.picasso" android:exported="false" android:name="com.squareup.picasso.PicassoProvider"/>
        <provider android:authorities="{package_name}.androidx-startup" android:exported="false" android:name="androidx.startup.InitializationProvider">
            <meta-data android:name="androidx.lifecycle.ProcessLifecycleInitializer" android:value="androidx.startup"/>
            <meta-data android:name="androidx.emoji2.text.EmojiCompatInitializer" android:value="androidx.startup"/>
            <meta-data android:name="androidx.profileinstaller.ProfileInstallerInitializer" android:value="androidx.startup"/>
        </provider>
        <uses-library android:name="org.apache.http.legacy" android:required="false"/>
    </application>
</manifest>
"""
    (decoded_dir / "AndroidManifest.xml").write_text(manifest, encoding="utf-8")


def write_xml_configs_and_app_name(decoded_dir: Path, app_name: str) -> None:
    net_cfg = """<?xml version="1.0" encoding="utf-8"?>
<network-security-config>
    <base-config cleartextTrafficPermitted="false" />
    <domain-config cleartextTrafficPermitted="true">
        <domain includeSubdomains="false">192.168.10.123</domain>
        <domain includeSubdomains="false">192.168.1.1</domain>
    </domain-config>
</network-security-config>
"""
    (decoded_dir / "res" / "xml" / "network_config.xml").write_text(net_cfg, encoding="utf-8")

    file_paths = """<?xml version="1.0" encoding="utf-8"?>
<paths>
    <external-files-path name="app_external_files" path="." />
    <external-path name="external_storage_root" path="." />
</paths>
"""
    (decoded_dir / "res" / "xml" / "file_paths.xml").write_text(file_paths, encoding="utf-8")

    updated_count = 0
    pattern = re.compile(r'(<string name="app_name">)[^<]*(</string>)')
    for strings_xml in (decoded_dir / "res").glob("values*/strings.xml"):
        content = strings_xml.read_text(encoding="utf-8")
        new_content, n = pattern.subn(rf"\g<1>{app_name}\g<2>", content)
        if n > 0:
            strings_xml.write_text(new_content, encoding="utf-8")
            updated_count += n
    if updated_count == 0:
        raise RuntimeError("Failed to update any app_name entries in res/values*/strings.xml")
    print(f"Updated app_name to '{app_name}' in {updated_count} strings.xml files")


def patch_smali(smali_dir: Path, app_name: str) -> None:
    # 1. Apps.smali
    apps_path = smali_dir / "com" / "wifiview" / "config" / "Apps.smali"
    apps = apps_path.read_text(encoding="utf-8").replace("\r\n", "\n")
    apps = replace_method(
        apps,
        ".method public onCreate()V",
        """
.method public onCreate()V
    .registers 3

    invoke-super {p0}, Landroid/app/Application;->onCreate()V

    invoke-virtual {p0}, Lcom/wifiview/config/Apps;->getApplicationContext()Landroid/content/Context;

    move-result-object v0

    sput-object v0, Lcom/wifiview/config/Apps;->mAppsContext:Landroid/content/Context;

    new-instance v0, Lcom/wifiview/nativelibs/CmdSocket;

    invoke-virtual {p0}, Lcom/wifiview/config/Apps;->getApplicationContext()Landroid/content/Context;

    move-result-object v1

    invoke-direct {v0, v1}, Lcom/wifiview/nativelibs/CmdSocket;-><init>(Landroid/content/Context;)V

    sput-object v0, Lcom/wifiview/config/Apps;->cmdSocket:Lcom/wifiview/nativelibs/CmdSocket;

    invoke-virtual {v0}, Lcom/wifiview/nativelibs/CmdSocket;->startRunKeyThread()V

    new-instance v0, Landroid/os/StrictMode$VmPolicy$Builder;

    invoke-direct {v0}, Landroid/os/StrictMode$VmPolicy$Builder;-><init>()V

    invoke-virtual {v0}, Landroid/os/StrictMode$VmPolicy$Builder;->build()Landroid/os/StrictMode$VmPolicy;

    move-result-object v0

    invoke-static {v0}, Landroid/os/StrictMode;->setVmPolicy(Landroid/os/StrictMode$VmPolicy;)V

    return-void
.end method
""",
        "Apps.onCreate",
    )
    apps_path.write_text(apps, encoding="utf-8")

    # 2. LoadingActivity.smali
    loading_path = smali_dir / "com" / "wifiview" / "activity" / "LoadingActivity.smali"
    loading = loading_path.read_text(encoding="utf-8").replace("\r\n", "\n")
    loading = replace_method(
        loading,
        ".method public loadAd()V",
        """
.method public loadAd()V
    .registers 2

    const/4 v0, 0x1

    iput-boolean v0, p0, Lcom/wifiview/activity/LoadingActivity;->canJump:Z

    invoke-virtual {p0}, Lcom/wifiview/activity/LoadingActivity;->startMain()V

    return-void
.end method
""",
        "LoadingActivity.loadAd",
    )
    loading_path.write_text(loading, encoding="utf-8")

    # 3. CheckPermissonActivity.smali
    check_path = smali_dir / "com" / "wifiview" / "activity" / "CheckPermissonActivity.smali"
    check = check_path.read_text(encoding="utf-8").replace("\r\n", "\n")
    check = replace_method(
        check,
        ".method protected onResume()V",
        """
.method protected onResume()V
    .registers 1

    invoke-super {p0}, Landroidx/appcompat/app/AppCompatActivity;->onResume()V

    return-void
.end method
""",
        "CheckPermissonActivity.onResume",
    )
    check_path.write_text(check, encoding="utf-8")

    # 4. HomePagerActivity.smali
    home_path = smali_dir / "com" / "wifiview" / "activity" / "HomePagerActivity.smali"
    home = home_path.read_text(encoding="utf-8").replace("\r\n", "\n")
    home = replace_method(
        home,
        ".method private getConnectWifiSsid()Ljava/lang/String;",
        f"""
.method private getConnectWifiSsid()Ljava/lang/String;
    .registers 4

    :try_start_0
    invoke-virtual {{p0}}, Lcom/wifiview/activity/HomePagerActivity;->getApplicationContext()Landroid/content/Context;

    move-result-object v0

    const-string v1, "wifi"

    invoke-virtual {{v0, v1}}, Landroid/content/Context;->getSystemService(Ljava/lang/String;)Ljava/lang/Object;

    move-result-object v0

    check-cast v0, Landroid/net/wifi/WifiManager;

    if-eqz v0, :cond_fallback

    invoke-virtual {{v0}}, Landroid/net/wifi/WifiManager;->getConnectionInfo()Landroid/net/wifi/WifiInfo;

    move-result-object v0

    if-eqz v0, :cond_fallback

    invoke-virtual {{v0}}, Landroid/net/wifi/WifiInfo;->getSSID()Ljava/lang/String;

    move-result-object v0

    if-eqz v0, :cond_fallback

    invoke-virtual {{v0}}, Ljava/lang/String;->isEmpty()Z

    move-result v1

    if-nez v1, :cond_fallback

    invoke-virtual {{v0}}, Ljava/lang/String;->toLowerCase()Ljava/lang/String;

    move-result-object v1

    const-string v2, "unknown"

    invoke-virtual {{v1, v2}}, Ljava/lang/String;->contains(Ljava/lang/CharSequence;)Z

    move-result v1
    :try_end_end
    .catch Ljava/lang/Throwable; {{:try_start_0 .. :try_end_end}} :catch_err

    if-nez v1, :cond_fallback

    return-object v0

    :catch_err
    :cond_fallback
    const-string v0, "{app_name}"

    return-object v0
.end method
""",
        "HomePagerActivity.getConnectWifiSsid",
    )
    home = replace_method(
        home,
        ".method private loadAndShowConsentFormIfRequired()V",
        """
.method private loadAndShowConsentFormIfRequired()V
    .registers 3

    iget-object v0, p0, Lcom/wifiview/activity/HomePagerActivity;->iv_Home_set:Landroid/widget/ImageView;

    if-eqz v0, :cond_done

    const/16 v1, 0x8

    invoke-virtual {v0, v1}, Landroid/widget/ImageView;->setVisibility(I)V

    :cond_done
    return-void
.end method
""",
        "HomePagerActivity.loadAndShowConsentFormIfRequired",
    )
    home = replace_method(
        home,
        ".method private oPenGPS()V",
        """
.method private oPenGPS()V
    .registers 1

    return-void
.end method
""",
        "HomePagerActivity.oPenGPS",
    )
    home = replace_method(
        home,
        ".method private searchBluetooth()V",
        """
.method private searchBluetooth()V
    .registers 3

    sget-boolean v0, Lcom/wifiview/config/Apps;->isConnect:Z

    if-eqz v0, :cond_not_connected

    const-class v0, Lcom/wifiview/activity/MainActivity;

    invoke-direct {p0, p0, v0}, Lcom/wifiview/activity/HomePagerActivity;->startIntent(Landroid/app/Activity;Ljava/lang/Class;)V

    return-void

    :cond_not_connected
    new-instance v0, Landroid/content/Intent;

    const-string v1, "android.settings.WIFI_SETTINGS"

    invoke-direct {v0, v1}, Landroid/content/Intent;-><init>(Ljava/lang/String;)V

    invoke-virtual {p0, v0}, Lcom/wifiview/activity/HomePagerActivity;->startActivity(Landroid/content/Intent;)V

    return-void
.end method
""",
        "HomePagerActivity.searchBluetooth",
    )
    home = replace_method(
        home,
        ".method private startScan()V",
        """
.method private startScan()V
    .registers 1

    return-void
.end method
""",
        "HomePagerActivity.startScan",
    )
    home = replace_method(
        home,
        ".method private startScan1()V",
        """
.method private startScan1()V
    .registers 1

    return-void
.end method
""",
        "HomePagerActivity.startScan1",
    )
    home = replace_method(
        home,
        ".method public checkLocationPermissions()V",
        """
.method public checkLocationPermissions()V
    .registers 1

    return-void
.end method
""",
        "HomePagerActivity.checkLocationPermissions",
    )
    home = replace_method(
        home,
        ".method protected onStop()V",
        """
.method protected onStop()V
    .registers 3

    invoke-super {p0}, Landroidx/appcompat/app/AppCompatActivity;->onStop()V

    const/4 v0, 0x0

    iput-boolean v0, p0, Lcom/wifiview/activity/HomePagerActivity;->isScan:Z

    iget-object v0, p0, Lcom/wifiview/activity/HomePagerActivity;->tv_Scan_device:Landroid/widget/TextView;

    const/4 v1, 0x4

    invoke-virtual {v0, v1}, Landroid/widget/TextView;->setVisibility(I)V

    iget-object v0, p0, Lcom/wifiview/activity/HomePagerActivity;->progress_circular:Landroid/widget/ProgressBar;

    invoke-virtual {v0, v1}, Landroid/widget/ProgressBar;->setVisibility(I)V

    iget-object v0, p0, Lcom/wifiview/activity/HomePagerActivity;->tv_Scan_device:Landroid/widget/TextView;

    invoke-virtual {v0, v1}, Landroid/widget/TextView;->setVisibility(I)V

    iget-object v0, p0, Lcom/wifiview/activity/HomePagerActivity;->tv_Scan_device:Landroid/widget/TextView;

    sget v1, Lcom/wifiview/john/hdwifi/R$string;->str_Search_device:I

    invoke-virtual {v0, v1}, Landroid/widget/TextView;->setText(I)V

    return-void
.end method
""",
        "HomePagerActivity.onStop",
    )
    home = replace_method(
        home,
        ".method public searchBluetoothDevice()V",
        """
.method public searchBluetoothDevice()V
    .registers 1

    return-void
.end method
""",
        "HomePagerActivity.searchBluetoothDevice",
    )
    home = replace_method(
        home,
        ".method public startLocation()V",
        """
.method public startLocation()V
    .registers 1

    return-void
.end method
""",
        "HomePagerActivity.startLocation",
    )
    home_path.write_text(home, encoding="utf-8")

    # 5. HomePagerActivity$6.smali
    home6_path = smali_dir / "com" / "wifiview" / "activity" / "HomePagerActivity$6.smali"
    home6 = home6_path.read_text(encoding="utf-8").replace("\r\n", "\n")
    home6 = replace_method(
        home6,
        ".method public onClick(Landroid/view/View;)V",
        """
.method public onClick(Landroid/view/View;)V
    .registers 3

    invoke-virtual {p1}, Landroid/view/View;->getId()I

    move-result p1

    sget v0, Lcom/wifiview/john/hdwifi/R$id;->tv_start:I

    if-eq p1, v0, :cond_start

    sget v0, Lcom/wifiview/john/hdwifi/R$id;->iv_start:I

    if-eq p1, v0, :cond_start

    sget v0, Lcom/wifiview/john/hdwifi/R$id;->layout_tips:I

    if-ne p1, v0, :cond_other

    goto :cond_start

    :cond_other
    sget v0, Lcom/wifiview/john/hdwifi/R$id;->btn_confirm:I

    if-ne p1, v0, :cond_policy

    return-void

    :cond_policy
    sget v0, Lcom/wifiview/john/hdwifi/R$id;->iv_personalcenter:I

    if-ne p1, v0, :cond_photo

    iget-object p1, p0, Lcom/wifiview/activity/HomePagerActivity$6;->this$0:Lcom/wifiview/activity/HomePagerActivity;

    const-class v0, Lcom/wifiview/activity/PolicyActivity;

    invoke-static {p1, p1, v0}, Lcom/wifiview/activity/HomePagerActivity;->access$900(Lcom/wifiview/activity/HomePagerActivity;Landroid/app/Activity;Ljava/lang/Class;)V

    return-void

    :cond_photo
    sget v0, Lcom/wifiview/john/hdwifi/R$id;->iv_Home_photo:I

    if-ne p1, v0, :cond_done

    iget-object p1, p0, Lcom/wifiview/activity/HomePagerActivity$6;->this$0:Lcom/wifiview/activity/HomePagerActivity;

    const-class v0, Lcom/wifiview/activity/PlaybackActivity;

    invoke-static {p1, p1, v0}, Lcom/wifiview/activity/HomePagerActivity;->access$900(Lcom/wifiview/activity/HomePagerActivity;Landroid/app/Activity;Ljava/lang/Class;)V

    :cond_done
    return-void

    :cond_start
    iget-object p1, p0, Lcom/wifiview/activity/HomePagerActivity$6;->this$0:Lcom/wifiview/activity/HomePagerActivity;

    invoke-static {p1}, Lcom/wifiview/activity/HomePagerActivity;->access$800(Lcom/wifiview/activity/HomePagerActivity;)V

    return-void
.end method
""",
        "HomePagerActivity$6.onClick",
    )
    home6_path.write_text(home6, encoding="utf-8")

    # 6. HomePagerActivity$9.smali
    home9_path = smali_dir / "com" / "wifiview" / "activity" / "HomePagerActivity$9.smali"
    home9 = home9_path.read_text(encoding="utf-8").replace("\r\n", "\n")
    home9 = replace_exact(
        home9,
        "    const/16 v3, 0x1229\n\n    if-eq v0, v3, :cond_32\n\n",
        "",
        "HomePagerActivity$9 what==0x1229 jump",
    )
    home9_pattern = re.compile(
        r"    \.line 885\n    :cond_32\n.*?    goto :goto_19\n\n(?=    \.line 864\n    :cond_8e)",
        flags=re.DOTALL,
    )
    home9, n = home9_pattern.subn("", home9, count=1)
    if n != 1:
        raise RuntimeError(f"Expected 1 match for HomePagerActivity$9 :cond_32 block, got {n}")
    home9_path.write_text(home9, encoding="utf-8")

    # 7. PersonalCenterActivity.smali
    pc_path = smali_dir / "com" / "wifiview" / "activity" / "PersonalCenterActivity.smali"
    pc = pc_path.read_text(encoding="utf-8").replace("\r\n", "\n")
    pc = replace_method(
        pc,
        ".method private loadAndShowConsentFormIfRequired()V",
        """
.method private loadAndShowConsentFormIfRequired()V
    .registers 1

    return-void
.end method
""",
        "PersonalCenterActivity.loadAndShowConsentFormIfRequired",
    )
    pc_path.write_text(pc, encoding="utf-8")

    # 8. GoogleMobileAdsConsentManager.smali
    gm_path = smali_dir / "com" / "wifiview" / "activity" / "GoogleMobileAdsConsentManager.smali"
    gm = gm_path.read_text(encoding="utf-8").replace("\r\n", "\n")
    gm = replace_method(
        gm,
        ".method private constructor <init>(Landroid/content/Context;)V",
        """
.method private constructor <init>(Landroid/content/Context;)V
    .registers 2

    invoke-direct {p0}, Ljava/lang/Object;-><init>()V

    const/4 p1, 0x0

    iput-object p1, p0, Lcom/wifiview/activity/GoogleMobileAdsConsentManager;->consentInformation:Lcom/google/android/ump/ConsentInformation;

    return-void
.end method
""",
        "GoogleMobileAdsConsentManager.<init>",
    )
    gm = replace_method(
        gm,
        ".method public canRequestAds()Z",
        """
.method public canRequestAds()Z
    .registers 2

    const/4 v0, 0x0

    return v0
.end method
""",
        "GoogleMobileAdsConsentManager.canRequestAds",
    )
    gm = replace_method(
        gm,
        ".method public gatherConsent(Landroid/app/Activity;Lcom/wifiview/activity/GoogleMobileAdsConsentManager$OnConsentGatheringCompleteListener;)V",
        """
.method public gatherConsent(Landroid/app/Activity;Lcom/wifiview/activity/GoogleMobileAdsConsentManager$OnConsentGatheringCompleteListener;)V
    .registers 3

    return-void
.end method
""",
        "GoogleMobileAdsConsentManager.gatherConsent",
    )
    gm = replace_method(
        gm,
        ".method public isPrivacyOptionsRequired()Z",
        """
.method public isPrivacyOptionsRequired()Z
    .registers 2

    const/4 v0, 0x0

    return v0
.end method
""",
        "GoogleMobileAdsConsentManager.isPrivacyOptionsRequired",
    )
    gm = replace_method(
        gm,
        ".method public showPrivacyOptionsForm(Landroid/app/Activity;Lcom/google/android/ump/ConsentForm$OnConsentFormDismissedListener;)V",
        """
.method public showPrivacyOptionsForm(Landroid/app/Activity;Lcom/google/android/ump/ConsentForm$OnConsentFormDismissedListener;)V
    .registers 3

    return-void
.end method
""",
        "GoogleMobileAdsConsentManager.showPrivacyOptionsForm",
    )
    gm_path.write_text(gm, encoding="utf-8")
    print("Patched all 8 com.wifiview smali files successfully")


def purge_bloat(decoded_dir: Path) -> None:
    lib_dir = decoded_dir / "lib" / "arm64-v8a"
    for so in UNUSED_SOS:
        p = lib_dir / so
        if p.exists():
            p.unlink()

    assets_dir = decoded_dir / "assets"
    for item in AD_ASSETS:
        p = assets_dir / item
        if p.is_dir():
            shutil.rmtree(p)
        elif p.exists():
            p.unlink()

    unknown_dir = decoded_dir / "unknown"
    if unknown_dir.exists():
        for pat in AD_UNKNOWN_PATTERNS:
            for p in unknown_dir.glob(pat):
                if p.is_file():
                    p.unlink()


def parse_axml_tree(data: bytes) -> tuple[list[tuple[str, dict[str, str]]], list[str]]:
    off = 8
    strings: list[str] = []
    elems: list[tuple[str, dict[str, str]]] = []
    while off < len(data):
        ctype, hsz, csz = struct.unpack_from("<HHI", data, off)
        if csz == 0:
            break
        if ctype == 0x0001:
            scnt, _stcnt, flags, soff, _st_off = struct.unpack_from("<IIIII", data, off + 8)
            utf8 = bool(flags & (1 << 8))
            offsets = struct.unpack_from(f"<{scnt}I", data, off + hsz)
            base_str = off + soff
            for o in offsets:
                p = base_str + o
                if utf8:
                    b = data[p]
                    p += 1
                    if b & 0x80:
                        p += 1
                    blen = data[p]
                    p += 1
                    if blen & 0x80:
                        blen = ((blen & 0x7F) << 8) | data[p]
                        p += 1
                    strings.append(data[p : p + blen].decode("utf-8", "replace"))
                else:
                    slen = struct.unpack_from("<H", data, p)[0]
                    p += 2
                    if slen & 0x8000:
                        slen = ((slen & 0x7FFF) << 16) | struct.unpack_from("<H", data, p)[0]
                        p += 2
                    strings.append(data[p : p + slen * 2].decode("utf-16le", "replace"))
        elif ctype == 0x0102:
            _ns, name_idx, attr_start, attr_size, attr_cnt = struct.unpack_from("<iiHHH", data, off + 16)
            tag = strings[name_idx]
            attrs: dict[str, str] = {}
            aoff = off + 16 + attr_start
            for i in range(attr_cnt):
                _ans, aname, araw, _asz, _ares, atype, adata = struct.unpack_from(
                    "<iiiHBBI", data, aoff + i * attr_size
                )
                k = strings[aname]
                if araw != -1:
                    v = strings[araw]
                elif atype == 3:
                    v = strings[adata]
                elif atype == 18:
                    v = "true" if adata else "false"
                elif atype in (16, 17):
                    v = str(adata)
                else:
                    v = f"0x{adata:x}"
                attrs[k] = v
            elems.append((tag, attrs))
        off += csz
    return elems, strings


def verify_apk(apk_path: Path, signer_jar: Path, package_name: str, app_name: str) -> None:
    run_cmd(["java", "-jar", str(signer_jar), "-y", "--verbose", "-a", str(apk_path)])

    with zipfile.ZipFile(apk_path) as z:
        names = z.namelist()
        elems, _ = parse_axml_tree(z.read("AndroidManifest.xml"))
        manifest_attrs = dict(elems[0][1])
        assert manifest_attrs.get("package") == package_name, f"Bad package: {manifest_attrs}"
        assert "requiredSplitTypes" not in manifest_attrs, "requiredSplitTypes still present"

        perms = [a["name"] for t, a in elems if t == "uses-permission"]
        expected_perms = {
            "android.permission.INTERNET",
            "android.permission.ACCESS_NETWORK_STATE",
            "android.permission.CHANGE_NETWORK_STATE",
            "android.permission.ACCESS_WIFI_STATE",
        }
        assert set(perms) == expected_perms and len(perms) == 4, f"Unexpected perms: {perms}"
        for forbidden in ("permission", "queries", "uses-feature", "service", "receiver"):
            assert not any(t == forbidden for t, _ in elems), f"Unexpected <{forbidden}>"

        app_attrs = [a for t, a in elems if t == "application"][0]
        assert app_attrs.get("label") == app_name, f"Bad label: {app_attrs.get('label')}"
        assert "persistent" not in app_attrs, "persistent still present"
        assert app_attrs.get("extractNativeLibs") == "true"

        acts = [(a["name"], a.get("exported")) for t, a in elems if t == "activity"]
        assert len(acts) == 9 and all(n.startswith("com.wifiview.activity.") for n, _ in acts)
        assert [n for n, e in acts if e == "true"] == ["com.wifiview.activity.LoadingActivity"]

        provs = [(a["name"], a.get("authorities")) for t, a in elems if t == "provider"]
        assert len(provs) == 3 and all(auth.startswith(f"{package_name}.") for _, auth in provs)

        arsc_info = z.getinfo("resources.arsc")
        assert arsc_info.compress_type == 0, "resources.arsc must be STORED"
        with open(apk_path, "rb") as raw:
            raw.seek(arsc_info.header_offset)
            lh = raw.read(30)
            _, _, _, _, _, _, _, _, _, fnlen, exlen = struct.unpack("<IHHHHHIIIHH", lh)
            data_offset = arsc_info.header_offset + 30 + fnlen + exlen
        assert data_offset % 4 == 0, f"resources.arsc not 4-byte aligned: {data_offset}"

        arsc = z.read("resources.arsc")
        assert package_name.encode("utf-16le") in arsc
        assert app_name.encode("utf-8") in arsc
        assert "未连接".encode("utf-8") in arsc and "点击连接设备".encode("utf-8") in arsc

        sos = [n for n in names if n.startswith("lib/")]
        assert sos == ["lib/arm64-v8a/libmlcamera-2.5.so"], f"Unexpected .so files: {sos}"
        assert any("zh" in n and "wifi_set" in n for n in names), "zh wifi_set drawable missing"
        assert not any(
            k in n for n in names if n.startswith("assets/") for k in ("audience_network", "omsdk", "mbridge", "aps-mraid", "dtb-m")
        )

        nc_elems, nc_strs = parse_axml_tree(z.read("res/xml/network_config.xml"))
        assert any(t == "base-config" and a.get("cleartextTrafficPermitted") == "false" for t, a in nc_elems)
        assert "192.168.10.123" in nc_strs and "192.168.1.1" in nc_strs
        fp_elems, _ = parse_axml_tree(z.read("res/xml/file_paths.xml"))
        assert any(t == "external-files-path" for t, _ in fp_elems)

        # Verify patched bytecode in classes6.dex
        dex = z.read("classes6.dex")
        str_cnt, str_off = struct.unpack_from("<II", dex, 56)
        type_cnt, type_off = struct.unpack_from("<II", dex, 64)
        proto_cnt, proto_off = struct.unpack_from("<II", dex, 72)
        meth_cnt, meth_off = struct.unpack_from("<II", dex, 88)
        cls_cnt, cls_off = struct.unpack_from("<II", dex, 96)
        str_offs = struct.unpack_from(f"<{str_cnt}I", dex, str_off)

        def get_str(idx: int) -> str:
            p = str_offs[idx]
            while dex[p] & 0x80:
                p += 1
            p += 1
            return dex[p : dex.index(b"\x00", p)].decode("utf-8", "replace")

        type_ids = struct.unpack_from(f"<{type_cnt}I", dex, type_off)

        def get_type(idx: int) -> str:
            return get_str(type_ids[idx])

        def get_proto(idx: int) -> str:
            _s, ret_idx, po = struct.unpack_from("<III", dex, proto_off + idx * 12)
            ps = (
                [get_type(struct.unpack_from("<H", dex, po + 4 + j * 2)[0]) for j in range(struct.unpack_from("<I", dex, po)[0])]
                if po
                else []
            )
            return f"({''.join(ps)}){get_type(ret_idx)}"

        def get_method(idx: int) -> str:
            c, p, n = struct.unpack_from("<HHI", dex, meth_off + idx * 8)
            return f"{get_type(c)}->{get_str(n)}{get_proto(p)}"

        def read_uleb(p: int) -> tuple[int, int]:
            r, sh = 0, 0
            while True:
                b = dex[p]
                p += 1
                r |= (b & 0x7F) << sh
                if not (b & 0x80):
                    return r, p
                sh += 7

        op_len = {
            0x00: 1, 0x01: 1, 0x02: 2, 0x03: 3, 0x04: 1, 0x05: 2, 0x06: 3, 0x07: 1, 0x08: 2, 0x09: 3,
            0x0A: 1, 0x0B: 1, 0x0C: 1, 0x0D: 1, 0x0E: 1, 0x0F: 1, 0x10: 1, 0x11: 1, 0x12: 1, 0x13: 2,
            0x14: 3, 0x15: 2, 0x16: 2, 0x17: 3, 0x18: 5, 0x19: 2, 0x1A: 2, 0x1B: 3, 0x1C: 2, 0x1D: 1,
            0x1E: 1, 0x1F: 2, 0x20: 2, 0x21: 1, 0x22: 2, 0x23: 2, 0x24: 3, 0x25: 3, 0x26: 3, 0x27: 1,
            0x28: 1, 0x29: 2, 0x2A: 3, 0x2B: 3, 0x2C: 3,
            **{op: 2 for op in range(0x2D, 0x3E)},
            **{op: 2 for op in range(0x44, 0x6E)},
            **{op: 3 for op in range(0x6E, 0x79)},
            **{op: 1 for op in range(0x7B, 0x90)},
            **{op: 2 for op in range(0x90, 0xB0)},
            **{op: 1 for op in range(0xB0, 0xD0)},
            **{op: 2 for op in range(0xD0, 0xE3)},
        }

        def scan(coff: int) -> tuple[list[str], list[str], list[str]]:
            if coff == 0:
                return [], [], []
            isz = struct.unpack_from("<I", dex, coff + 12)[0]
            base = coff + 16
            k = 0
            ss, ms, ts = [], [], []
            while k < isz:
                w = struct.unpack_from("<H", dex, base + k * 2)[0]
                op = w & 0xFF
                if w == 0x0100:
                    k += struct.unpack_from("<H", dex, base + (k + 1) * 2)[0] * 2 + 4
                    continue
                if w == 0x0200:
                    k += struct.unpack_from("<H", dex, base + (k + 1) * 2)[0] * 4 + 2
                    continue
                if w == 0x0300:
                    ew, sz = struct.unpack_from("<HI", dex, base + (k + 1) * 2)
                    k += (sz * ew + 1) // 2 + 4
                    continue
                if op == 0x1A:
                    ss.append(get_str(struct.unpack_from("<H", dex, base + (k + 1) * 2)[0]))
                elif op == 0x1B:
                    ss.append(get_str(struct.unpack_from("<I", dex, base + (k + 1) * 2)[0]))
                elif op in (0x1C, 0x1F, 0x20, 0x22, 0x23):
                    ts.append(get_type(struct.unpack_from("<H", dex, base + (k + 1) * 2)[0]))
                elif 0x6E <= op <= 0x78 and op != 0x73:
                    ms.append(get_method(struct.unpack_from("<H", dex, base + (k + 1) * 2)[0]))
                k += op_len.get(op, 1)
            return ss, ms, ts

        found: dict[str, tuple[list[str], list[str], list[str]]] = {}
        for i in range(cls_cnt):
            cidx, _, _, _, _, _, cdo, _ = struct.unpack_from("<IIIIIIII", dex, cls_off + i * 32)
            cn = get_type(cidx)
            if not cn.startswith("Lcom/wifiview/") or cdo == 0:
                continue
            p = cdo
            sf, p = read_uleb(p)
            inf, p = read_uleb(p)
            dm, p = read_uleb(p)
            vm, p = read_uleb(p)
            for _ in range(sf + inf):
                _, p = read_uleb(p)
                _, p = read_uleb(p)
            for mc in (dm, vm):
                midx = 0
                for _ in range(mc):
                    d, p = read_uleb(p)
                    midx += d
                    _, p = read_uleb(p)
                    coff, p = read_uleb(p)
                    found[get_method(midx)] = scan(coff)

        ss, ms, _ = found["Lcom/wifiview/config/Apps;->onCreate()V"]
        assert not any("unad" in x.lower() for x in ss + ms)
        ss, ms, _ = found["Lcom/wifiview/activity/LoadingActivity;->loadAd()V"]
        assert not any("unad" in x.lower() for x in ss + ms) and any("startMain" in m for m in ms)
        _, ms, _ = found["Lcom/wifiview/activity/CheckPermissonActivity;->onResume()V"]
        assert not any("checkPermissions" in m for m in ms)
        ss, ms, _ = found["Lcom/wifiview/activity/HomePagerActivity$6;->onClick(Landroid/view/View;)V"]
        assert not any(k in x for x in ss + ms for k in ("hasLocationPermission", "readFirst1", "GoogleMobileAdsConsentManager"))
        ss, ms, ts = found["Lcom/wifiview/activity/HomePagerActivity;->searchBluetooth()V"]
        assert "android.settings.WIFI_SETTINGS" in ss and "Lcom/wifiview/activity/MainActivity;" in ts
        assert not any(k in x.lower() for x in ss + ms for k in ("bluetooth", "location", "gps"))
        ss, _, _ = found["Lcom/wifiview/activity/HomePagerActivity;->getConnectWifiSsid()Ljava/lang/String;"]
        assert app_name in ss and "unknown" in ss
        ss, ms, _ = found["Lcom/wifiview/activity/HomePagerActivity;->onStop()V"]
        assert not any("bluetooth" in x.lower() for x in ss + ms)
        ss, ms, _ = found["Lcom/wifiview/activity/HomePagerActivity$9;->handleMessage(Landroid/os/Message;)Z"]
        assert not any(k in x for x in ss + ms for k in ("ACCESS_FINE_LOCATION", "BLUETOOTH_SCAN", "BLUETOOTH_CONNECT"))
        _, ms, _ = found["Lcom/wifiview/activity/PersonalCenterActivity;->loadAndShowConsentFormIfRequired()V"]
        assert len(ms) == 0
        _, ms, _ = found["Lcom/wifiview/activity/GoogleMobileAdsConsentManager;->gatherConsent(Landroid/app/Activity;Lcom/wifiview/activity/GoogleMobileAdsConsentManager$OnConsentGatheringCompleteListener;)V"]
        assert len(ms) == 0

    sha256 = hashlib.sha256(apk_path.read_bytes()).hexdigest()
    size = apk_path.stat().st_size
    print(f"[PASS] All manifest, alignment, resource, asset, and bytecode checks passed!")
    print(f"Output : {apk_path}")
    print(f"Size   : {size} bytes ({size / (1024 * 1024):.2f} MiB)")
    print(f"SHA256 : {sha256}")


def main() -> None:
    parser = argparse.ArgumentParser(description="Build Pure Look (minimal-permission, ad-free AIR-Look 3.0)")
    parser.add_argument("--input", required=True, help="Path to AIR-Look_3.0_APKPure.xapk (or universal .apk)")
    parser.add_argument("--output", default="Pure-Look_3.0.apk", help="Output signed APK path")
    parser.add_argument("--tools-dir", default="tools", help="Directory for JAR build tools")
    parser.add_argument("--work-dir", default=".work", help="Temporary working directory")
    parser.add_argument("--keystore", default="pure_look.jks", help="Signing keystore path (generated if missing)")
    parser.add_argument("--ks-alias", default="purelook", help="Keystore alias")
    parser.add_argument("--ks-pass", default="purelook", help="Keystore and key password")
    parser.add_argument("--package-name", default="com.air.airlook.pure", help="Target Android applicationId")
    parser.add_argument("--app-name", default="Pure Look", help="Target Android launcher label")
    args = parser.parse_args()

    input_path = Path(args.input).resolve()
    output_path = Path(args.output).resolve()
    tools_dir = Path(args.tools_dir).resolve()
    work_dir = Path(args.work_dir).resolve()
    keystore_path = Path(args.keystore).resolve()

    if not input_path.exists():
        raise FileNotFoundError(f"Input file not found: {input_path}")

    tools = ensure_tools(tools_dir)

    if work_dir.exists():
        shutil.rmtree(work_dir)
    work_dir.mkdir(parents=True, exist_ok=True)

    # 1. Merge XAPK splits if needed
    merged_apk = work_dir / "merged.apk"
    if input_path.suffix.lower() == ".xapk":
        xapk_dir = work_dir / "xapk_extracted"
        xapk_dir.mkdir()
        with zipfile.ZipFile(input_path) as z:
            z.extractall(xapk_dir)
        run_cmd(["java", "-jar", str(tools["APKEditor.jar"]), "m", "-f", "-i", str(xapk_dir), "-o", str(merged_apk)])
    else:
        shutil.copy2(input_path, merged_apk)

    # 2. Decode resources without disassembling all 7 dex files
    decoded_dir = work_dir / "decoded"
    run_cmd(["java", "-jar", str(tools["apktool.jar"]), "d", "-s", "-f", str(merged_apk), "-o", str(decoded_dir)])

    # 3. Disassemble only classes6.dex
    smali_dir = work_dir / "smali_classes6"
    run_cmd(["java", "-jar", str(tools["baksmali.jar"]), "d", str(decoded_dir / "classes6.dex"), "-o", str(smali_dir)])

    # 4. Patch manifest, XML configs, app_name strings, and smali
    write_clean_manifest(decoded_dir, args.package_name, args.app_name)
    write_xml_configs_and_app_name(decoded_dir, args.app_name)
    patch_smali(smali_dir, args.app_name)

    # 5. Reassemble classes6.dex and purge bloat libs/assets
    run_cmd(["java", "-jar", str(tools["smali.jar"]), "a", "--api", "24", str(smali_dir), "-o", str(decoded_dir / "classes6.dex")])
    purge_bloat(decoded_dir)

    # 6. Rebuild APK
    unsigned_apk = work_dir / "unsigned.apk"
    run_cmd(["java", "-jar", str(tools["apktool.jar"]), "b", str(decoded_dir), "-o", str(unsigned_apk)])

    # 7. Generate keystore if missing and align + sign (v2/v3)
    if not keystore_path.exists():
        keystore_path.parent.mkdir(parents=True, exist_ok=True)
        run_cmd([
            "keytool", "-genkeypair", "-v",
            "-keystore", str(keystore_path),
            "-storetype", "PKCS12",
            "-alias", args.ks_alias,
            "-keyalg", "RSA",
            "-keysize", "2048",
            "-validity", "10000",
            "-storepass", args.ks_pass,
            "-keypass", args.ks_pass,
            "-dname", f"CN={args.app_name}, OU=Pure, O=Local, L=Local, S=Local, C=CN",
        ])

    signed_dir = work_dir / "signed_out"
    signed_dir.mkdir()
    run_cmd([
        "java", "-jar", str(tools["uber-apk-signer.jar"]),
        "-a", str(unsigned_apk),
        "--ks", str(keystore_path),
        "--ksAlias", args.ks_alias,
        "--ksPass", args.ks_pass,
        "--ksKeyPass", args.ks_pass,
        "-o", str(signed_dir),
    ])

    signed_apks = list(signed_dir.glob("*.apk"))
    if not signed_apks:
        raise RuntimeError("uber-apk-signer did not produce a signed APK")
    output_path.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(signed_apks[0], output_path)

    # 8. Verify output APK thoroughly
    verify_apk(output_path, tools["uber-apk-signer.jar"], args.package_name, args.app_name)


if __name__ == "__main__":
    try:
        main()
    except Exception as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        sys.exit(1)
