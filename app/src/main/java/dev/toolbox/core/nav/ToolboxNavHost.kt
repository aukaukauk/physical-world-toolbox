package dev.toolbox.core.nav

import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import dev.toolbox.core.perf.JankTracking
import dev.toolbox.feature.actimer.AcousticTimerRoute
import dev.toolbox.feature.altitude.AltitudeRoute
import dev.toolbox.feature.armeasure.ArMeasureRoute
import dev.toolbox.feature.attitude.AttitudeRoute
import dev.toolbox.feature.audiocheck.AudioCheckRoute
import dev.toolbox.feature.bankcard.BankCardRoute
import dev.toolbox.feature.barcode.BarcodeRoute
import dev.toolbox.feature.battery.BatteryRoute
import dev.toolbox.feature.beacon.BeaconRoute
import dev.toolbox.feature.blefinder.BleFinderRoute
import dev.toolbox.feature.blescan.BleScanRoute
import dev.toolbox.feature.blesensor.BleSensorRoute
import dev.toolbox.feature.bounce.BounceRoute
import dev.toolbox.feature.btclassic.BtClassicRoute
import dev.toolbox.feature.carperf.CarPerfRoute
import dev.toolbox.feature.category.CategoryRoute
import dev.toolbox.feature.celllog.CellLogRoute
import dev.toolbox.feature.cellsignal.CellSignalRoute
import dev.toolbox.feature.colorgen.ColorGenRoute
import dev.toolbox.feature.colorpick.ColorPickRoute
import dev.toolbox.feature.colortemp.ColorTempRoute
import dev.toolbox.feature.compass.CompassRoute
import dev.toolbox.feature.csranging.CsRangingRoute
import dev.toolbox.feature.datasource.DataSourceRoute
import dev.toolbox.feature.dice.DiceRoute
import dev.toolbox.feature.doppler.DopplerRoute
import dev.toolbox.feature.droneid.DroneIdRoute
import dev.toolbox.feature.dtmf.DtmfRoute
import dev.toolbox.feature.dualfreq.DualFreqRoute
import dev.toolbox.feature.elevator.ElevatorRoute
import dev.toolbox.feature.exposure.ExposureRoute
import dev.toolbox.feature.flicker.FlickerRoute
import dev.toolbox.feature.freefall.FreeFallRoute
import dev.toolbox.feature.friction.FrictionRoute
import dev.toolbox.feature.gatt.GattRoute
import dev.toolbox.feature.gmeter.GMeterRoute
import dev.toolbox.feature.gnsstime.GnssTimeRoute
import dev.toolbox.feature.gps.GpsRoute
import dev.toolbox.feature.hearing.HearingTestRoute
import dev.toolbox.feature.height.HeightRoute
import dev.toolbox.feature.hid.HidRoute
import dev.toolbox.feature.home.HomeRoute
import dev.toolbox.feature.inputtest.InputTestRoute
import dev.toolbox.feature.irlibrary.IrLibraryRoute
import dev.toolbox.feature.irremote.IrRemoteRoute
import dev.toolbox.feature.irshutter.IrShutterRoute
import dev.toolbox.feature.jumprope.JumpRopeRoute
import dev.toolbox.feature.level.LevelRoute
import dev.toolbox.feature.light.LightMeterRoute
import dev.toolbox.feature.mains.MainsRoute
import dev.toolbox.feature.metronome.MetronomeRoute
import dev.toolbox.feature.navmsg.NavMessageRoute
import dev.toolbox.feature.nfc.NfcRoute
import dev.toolbox.feature.noisegen.NoiseGenRoute
import dev.toolbox.feature.noiserng.NoiseRngRoute
import dev.toolbox.feature.pairrange.PairRangeRoute
import dev.toolbox.feature.passport.PassportRoute
import dev.toolbox.feature.pdr.PdrRoute
import dev.toolbox.feature.pitch.PitchRoute
import dev.toolbox.feature.protractor.ProtractorRoute
import dev.toolbox.feature.qrtransfer.QrTransferRoute
import dev.toolbox.feature.radioclock.RadioClockRoute
import dev.toolbox.feature.readerprobe.ReaderProbeRoute
import dev.toolbox.feature.records.RecordDetailRoute
import dev.toolbox.feature.reverb.ReverbRoute
import dev.toolbox.feature.rtt.WifiRttRoute
import dev.toolbox.feature.ruler.RulerRoute
import dev.toolbox.feature.satpass.SatPassRoute
import dev.toolbox.feature.scope.ScopeRoute
import dev.toolbox.feature.search.SearchRoute
import dev.toolbox.feature.sensorlist.SensorListRoute
import dev.toolbox.feature.sextant.SextantRoute
import dev.toolbox.feature.signalmap.SignalMapRoute
import dev.toolbox.feature.sky.SkyViewRoute
import dev.toolbox.feature.sonar.SonarRoute
import dev.toolbox.feature.sound.SoundLevelRoute
import dev.toolbox.feature.spectrum.SpectrumRoute
import dev.toolbox.feature.speed.SpeedometerRoute
import dev.toolbox.feature.steps.PedometerRoute
import dev.toolbox.feature.strobe.StrobeRoute
import dev.toolbox.feature.sunmoon.SunMoonRoute
import dev.toolbox.feature.tacho.TachoRoute
import dev.toolbox.feature.tagemu.TagEmuRoute
import dev.toolbox.feature.taptest.TapTestRoute
import dev.toolbox.feature.timegrapher.TimegrapherRoute
import dev.toolbox.feature.tonegen.ToneGenRoute
import dev.toolbox.feature.torch.TorchRoute
import dev.toolbox.feature.track.TrackRoute
import dev.toolbox.feature.trackers.TrackersRoute
import dev.toolbox.feature.usb.UsbRoute
import dev.toolbox.feature.uwb.UwbRoute
import dev.toolbox.feature.vibration.VibrationRoute
import dev.toolbox.feature.wifisignal.WifiSignalRoute
import dev.toolbox.ui.theme.LocalPageTransitions
import dev.toolbox.ui.theme.PageTransitions
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 导航图。每个页面的入口函数签名在这里固定下来：做页面的人只改自己包里的文件，不改这里。
 *
 * 首页 → 分类页 → 工具页；工具页 ↔ 数据源详情页。
 *
 * 转场：从卡片打开的页面从卡片展开、关闭时收回卡片，其余整屏横向滑动；返回只走系统返回手势（松手后才返回）和返回键，
 * 页面不跟手（见 [PageTransitionSpec] 和 `ui/theme/Transitions.kt`）。下面的 `composable` 是本包里的同名版本
 * （在 PageTransitionSpec.kt），它给每个页面套上转场需要的那一层（含页面展开完了没有的信号）。
 */
@Composable
fun ToolboxNavHost(
    modifier: Modifier = Modifier,
    navController: NavHostController = rememberNavController(),
) {
    val reduced = ToolboxTheme.motion.reduced
    // profile 包里把当前页面和是否在转场中交给掉帧记录（core/perf）；别的包里什么也不做
    JankTracking.TrackPageForJank(navController)
    SharedTransitionLayout(modifier) {
        val transitions = remember(this) { PageTransitions(this) }
        val spec = remember(transitions, reduced) { PageTransitionSpec(transitions, reduced) }
        CompositionLocalProvider(LocalPageTransitions provides transitions) {
            ToolboxNavGraph(
                navController = navController,
                spec = spec,
                modifier = Modifier.onSizeChanged { transitions.rootWidth = it.width.toFloat() },
            )
        }
    }
}

@Composable
private fun ToolboxNavGraph(navController: NavHostController, spec: PageTransitionSpec, modifier: Modifier) {
    NavHost(
        navController = navController,
        startDestination = Routes.HOME,
        modifier = modifier,
        enterTransition = spec.enter,
        exitTransition = spec.exit,
        popEnterTransition = spec.popEnter,
        popExitTransition = spec.popExit,
    ) {
        composable(Routes.HOME) { entry ->
            HomeRoute(nav = rememberNavigator(navController, entry))
        }
        composable(
            Routes.CATEGORY,
            arguments = listOf(navArgument(Routes.ARG_CATEGORY) { type = NavType.StringType }),
        ) { entry ->
            val category = Routes.parseCategory(entry.arguments?.getString(Routes.ARG_CATEGORY))
            if (category != null) CategoryRoute(category = category, nav = rememberNavigator(navController, entry))
        }
        composable(
            Routes.DATA_SOURCE,
            arguments = listOf(navArgument(Routes.ARG_SOURCE) { type = NavType.StringType }),
        ) { entry ->
            val key = Routes.parseSourceKey(entry.arguments?.getString(Routes.ARG_SOURCE))
            if (key != null) DataSourceRoute(key = key, nav = rememberNavigator(navController, entry))
        }
        composable(Routes.LIGHT_METER) { entry -> LightMeterRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.LEVEL) { entry -> LevelRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.COMPASS) { entry -> CompassRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.SOUND_LEVEL) { entry -> SoundLevelRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.SKY_VIEW) { entry -> SkyViewRoute(nav = rememberNavigator(navController, entry)) }

        // 光与色
        composable(Routes.COLOR_PICK) { entry -> ColorPickRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.COLOR_TEMP) { entry -> ColorTempRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.EXPOSURE) { entry -> ExposureRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.FLICKER) { entry -> FlickerRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.TORCH) { entry -> TorchRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.COLOR_GEN) { entry -> ColorGenRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.STROBE) { entry -> StrobeRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.BARCODE) { entry -> BarcodeRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.QR_TRANSFER) { entry -> QrTransferRoute(nav = rememberNavigator(navController, entry)) }

        // 声音
        composable(Routes.PITCH) { entry -> PitchRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.SCOPE) { entry -> ScopeRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.SPECTRUM) { entry -> SpectrumRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.ACOUSTIC_TIMER) { entry -> AcousticTimerRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.REVERB) { entry -> ReverbRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.TIMEGRAPHER) { entry -> TimegrapherRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.TONE_GEN) { entry -> ToneGenRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.NOISE_GEN) { entry -> NoiseGenRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.METRONOME) { entry -> MetronomeRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.BOUNCING_BALL) { entry -> BounceRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.TAP_TEST) { entry -> TapTestRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.ACOUSTIC_TACHOMETER) { entry -> TachoRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.MAINS_FREQUENCY) { entry -> MainsRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.DOPPLER) { entry -> DopplerRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.DTMF) { entry -> DtmfRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.HEARING_TEST) { entry -> HearingTestRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.RADIO_CLOCK) { entry -> RadioClockRoute(nav = rememberNavigator(navController, entry)) }

        // 运动与振动
        composable(Routes.G_METER) { entry -> GMeterRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.ATTITUDE) { entry -> AttitudeRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.VIBRATION) { entry -> VibrationRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.PEDOMETER) { entry -> PedometerRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.FREE_FALL) { entry -> FreeFallRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.FRICTION) { entry -> FrictionRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.ELEVATOR) { entry -> ElevatorRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.JUMP_ROPE) { entry -> JumpRopeRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.INDOOR_TRACK) { entry -> PdrRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.DICE) { entry -> DiceRoute(nav = rememberNavigator(navController, entry)) }

        // 尺寸与角度
        composable(Routes.RULER) { entry -> RulerRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.PROTRACTOR) { entry -> ProtractorRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.HEIGHT) { entry -> HeightRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.AR_MEASURE) { entry -> ArMeasureRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.SONAR) { entry -> SonarRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.WIFI_RTT) { entry -> WifiRttRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.UWB) { entry -> UwbRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.PAIR_RANGING) { entry -> PairRangeRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.BLE_CS_RANGING) { entry -> CsRangingRoute(nav = rememberNavigator(navController, entry)) }

        // 位置与导航
        composable(Routes.ALTITUDE) { entry -> AltitudeRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.GPS) { entry -> GpsRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.SPEEDOMETER) { entry -> SpeedometerRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.TRACK) { entry -> TrackRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.SUN_MOON) { entry -> SunMoonRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.SEXTANT) { entry -> SextantRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.SAT_PASS) { entry -> SatPassRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.VEHICLE_PERFORMANCE) { entry -> CarPerfRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.GNSS_TIME) { entry -> GnssTimeRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.NAV_MESSAGE) { entry -> NavMessageRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.DUAL_FREQ) { entry -> DualFreqRoute(nav = rememberNavigator(navController, entry)) }

        // 无线信号
        composable(Routes.CELL_SIGNAL) { entry -> CellSignalRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.WIFI_SIGNAL) { entry -> WifiSignalRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.BLE_SCAN) { entry -> BleScanRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.GATT) { entry -> GattRoute(nav = rememberNavigator(navController, entry), address = null) }
        composable(
            Routes.GATT_DEVICE,
            arguments = listOf(navArgument(Routes.ARG_ADDRESS) { type = NavType.StringType }),
        ) { entry ->
            val address = Routes.parseGattAddress(entry.arguments?.getString(Routes.ARG_ADDRESS))
            if (address != null) GattRoute(nav = rememberNavigator(navController, entry), address = address)
        }
        composable(Routes.NFC) { entry -> NfcRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.IR_REMOTE) { entry -> IrRemoteRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.CELL_LOG) { entry -> CellLogRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.SIGNAL_MAP) { entry -> SignalMapRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.BLE_FINDER) { entry -> BleFinderRoute(nav = rememberNavigator(navController, entry), address = null) }
        composable(
            Routes.BLE_FINDER_DEVICE,
            arguments = listOf(navArgument(Routes.ARG_ADDRESS) { type = NavType.StringType }),
        ) { entry ->
            val address = Routes.parseGattAddress(entry.arguments?.getString(Routes.ARG_ADDRESS))
            if (address != null) BleFinderRoute(nav = rememberNavigator(navController, entry), address = address)
        }
        composable(Routes.TRACKER_RADAR) { entry -> TrackersRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.BT_CLASSIC) { entry -> BtClassicRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.DRONE_ID) { entry -> DroneIdRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.BLE_BEACON) { entry -> BeaconRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.BLE_SENSOR) { entry -> BleSensorRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.BLUETOOTH_HID) { entry -> HidRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.TAG_EMULATOR) { entry -> TagEmuRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.READER_PROBE) { entry -> ReaderProbeRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.BANK_CARD) { entry -> BankCardRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.PASSPORT) { entry -> PassportRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.IR_LIBRARY) { entry -> IrLibraryRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.IR_SHUTTER) { entry -> IrShutterRoute(nav = rememberNavigator(navController, entry)) }

        // 设备本体
        composable(Routes.BATTERY) { entry -> BatteryRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.USB) { entry -> UsbRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.SENSOR_LIST) { entry -> SensorListRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.AUDIO_CHECK) { entry -> AudioCheckRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.INPUT_TEST) { entry -> InputTestRoute(nav = rememberNavigator(navController, entry)) }
        composable(Routes.NOISE_RNG) { entry -> NoiseRngRoute(nav = rememberNavigator(navController, entry)) }

        // 搜索、记录
        composable(Routes.SEARCH) { entry -> SearchRoute(nav = rememberNavigator(navController, entry)) }
        composable(
            Routes.RECORD,
            arguments = listOf(navArgument(Routes.ARG_RECORD) { type = NavType.StringType }),
        ) { entry ->
            val id = entry.arguments?.getString(Routes.ARG_RECORD)
            if (id != null) RecordDetailRoute(recordId = id, nav = rememberNavigator(navController, entry))
        }
    }
}

@Composable
private fun rememberNavigator(navController: NavHostController, entry: NavBackStackEntry): AppNavigator =
    remember(entry) { NavControllerNavigator(navController, entry) }
