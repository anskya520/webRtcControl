package com.hospital.agent.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.hardware.input.InputManager
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.RequiresApi

/**
 * 远程控制服务（AccessibilityService）
 * 使用无障碍服务模拟用户操作：点击、滑动、输入、按键
 * 兼容 Android 6.0+ (API 23)
 */
class RemoteControlService : AccessibilityService() {

    companion object {
        private const val TAG = "RemoteControlService"

        // 单例引用，供外部调用
        @Volatile
        private var instance: RemoteControlService? = null

        fun getInstance(): RemoteControlService? = instance
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        Log.i(TAG, "远程控制服务创建")
    }

    // 是否启用自动点击 MediaProjection 授权弹窗
    @Volatile
    var autoApproveMediaProjection = false

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                // 自动点击 MediaProjection 授权弹窗
                if (autoApproveMediaProjection && event.packageName == "com.android.systemui") {
                    tryAutoApproveMediaProjection()
                }
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                // 可选：记录界面变化
            }
        }
    }

    /**
     * 自动查找并点击 MediaProjection 授权弹窗的"开始"按钮
     * 弹窗由 SystemUI 发出，包含一个 Button 文本为 "开始" / "Start now" / "立即开始"
     */
    private fun tryAutoApproveMediaProjection() {
        try {
            val root = rootInActiveWindow ?: return
            val className = root.className?.toString() ?: ""
            // MediaProjection 授权弹窗的类名通常包含 "MediaProjectionPermission" 或是对话框
            val packageName = root.packageName?.toString() ?: ""
            Log.d(TAG, "检测到窗口变化: pkg=$packageName, class=$className")

            // 递归查找可点击的 Button
            val button = findApproveButton(root)
            if (button != null) {
                Log.i(TAG, "自动点击 MediaProjection 授权按钮")
                button.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                autoApproveMediaProjection = false // 点击后关闭自动模式
            }
        } catch (e: Exception) {
            Log.w(TAG, "自动点击MediaProjection弹窗失败", e)
        }
    }

    /**
     * 递归查找授权弹窗的确认按钮
     * 按钮文本匹配: "开始" / "Start now" / "立即开始" / "确定"
     */
    private fun findApproveButton(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        // 检查当前节点是否是 Button 且文本匹配
        if (node.className?.toString() == "android.widget.Button" ||
            node.isClickable) {
            val text = node.text?.toString() ?: ""
            if (text.contains("开始") || text.contains("Start") || text.contains("确定") ||
                text.contains("允许") || text.contains("Allow")) {
                return node
            }
        }
        // 递归查找子节点
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findApproveButton(child)
            if (found != null) return found
        }
        return null
    }

    override fun onInterrupt() {
        Log.w(TAG, "远程控制服务中断")
    }

    override fun onDestroy() {
        super.onDestroy()
        instance = null
        Log.i(TAG, "远程控制服务销毁")
    }

    // ===== 手势操作（兼容API 23-24） =====

    /**
     * 模拟点击屏幕坐标
     * @param x 屏幕X坐标
     * @param y 屏幕Y坐标
     * @param duration 按压时长（毫秒）
     * @return 是否成功
     */
    fun performTap(x: Float, y: Float, duration: Long = 100): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            performTapGestureApi24(x, y, duration)
        } else {
            performTapCompat(x, y)
        }
    }

    @RequiresApi(Build.VERSION_CODES.N)
    private fun performTapGestureApi24(x: Float, y: Float, duration: Long): Boolean {
        return try {
            val path = Path().apply { moveTo(x, y) }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, duration))
                .build()
            dispatchGesture(gesture, null, null)
        } catch (e: Exception) {
            Log.e(TAG, "点击失败: ($x, $y)", e)
            false
        }
    }

    private fun performTapCompat(x: Float, y: Float): Boolean {
        Log.d(TAG, "performTapCompat: ($x, $y) API=${Build.VERSION.SDK_INT}")

        // 方案1: 尝试通过反射注入 MotionEvent（需要系统签名/INJECT_EVENTS权限）
        if (injectTapMotionEvent(x, y)) {
            Log.d(TAG, "点击成功(MotionEvent注入): ($x, $y)")
            return true
        }
        Log.w(TAG, "MotionEvent注入失败，降级到节点查找")

        // 方案2: 通过无障碍节点查找点击
        val root = rootInActiveWindow
        if (root == null) {
            Log.w(TAG, "rootInActiveWindow为null，无法执行节点点击")
            return false
        }

        val node = findBestNodeAtPoint(root, x, y)
        val result = if (node != null) {
            Log.d(TAG, "找到节点: ${node.className}, clickable=${node.isClickable}")
            val clickResult = node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            if (!clickResult) {
                // 节点自身点击失败，尝试向上找父节点点击
                val parent = node.parent
                if (parent != null) {
                    Log.d(TAG, "尝试点击父节点: ${parent.className}")
                    val parentResult = parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    parent.recycle()
                    if (parentResult) {
                        Log.d(TAG, "父节点点击成功")
                    }
                    parentResult
                } else {
                    false
                }
            } else {
                clickResult
            }
        } else {
            Log.w(TAG, "未找到可点击节点: ($x, $y)")
            false
        }
        if (node != null && node !== root) node.recycle()
        return result
    }

    /**
     * 模拟滑动操作
     * @param x1 起始X坐标
     * @param y1 起始Y坐标
     * @param x2 终点X坐标
     * @param y2 终点Y坐标
     * @param duration 滑动时长（毫秒）
     * @return 是否成功
     */
    fun performSwipe(x1: Float, y1: Float, x2: Float, y2: Float, duration: Long = 300): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            performSwipeGestureApi24(x1, y1, x2, y2, duration)
        } else {
            performSwipeCompat(x1, y1, x2, y2)
        }
    }

    @RequiresApi(Build.VERSION_CODES.N)
    private fun performSwipeGestureApi24(x1: Float, y1: Float, x2: Float, y2: Float, duration: Long): Boolean {
        return try {
            val path = Path().apply {
                moveTo(x1, y1)
                lineTo(x2, y2)
            }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, duration))
                .build()
            dispatchGesture(gesture, null, null)
        } catch (e: Exception) {
            Log.e(TAG, "滑动失败: ($x1, $y1) -> ($x2, $y2)", e)
            false
        }
    }

    private fun performSwipeCompat(x1: Float, y1: Float, x2: Float, y2: Float): Boolean {
        Log.d(TAG, "performSwipeCompat: ($x1,$y1) -> ($x2,$y2) API=${Build.VERSION.SDK_INT}")

        // 方案1: 尝试注入MotionEvent
        if (injectSwipeMotionEvent(x1, y1, x2, y2)) {
            Log.d(TAG, "滑动成功(MotionEvent注入)")
            return true
        }
        Log.w(TAG, "MotionEvent注入失败，降级到节点滚动")

        // 方案2: 节点滚动（使用API 22即存在的FORWARD/BACKWARD，兼容性更好）
        val root = rootInActiveWindow
        if (root == null) {
            Log.w(TAG, "rootInActiveWindow为null，无法执行节点滚动")
            return false
        }
        val node = findBestNodeAtPoint(root, x1, y1)
        return if (node != null) {
            val dx = x2 - x1
            val dy = y2 - y1
            val action = when {
                kotlin.math.abs(dy) > kotlin.math.abs(dx) -> {
                    // 垂直滑动：向下用FORWARD，向上用BACKWARD
                    if (dy > 0) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                    else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                }
                else -> {
                    // 水平滑动：同样用FORWARD/BACKWARD（大多数控件支持）
                    if (dx > 0) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                    else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                }
            }
            val result = node.performAction(action)
            if (node !== root) node.recycle()
            result
        } else {
            Log.w(TAG, "未找到可滚动节点")
            false
        }
    }

    /**
     * 输入文字
     * 优先尝试在focused输入框中输入，否则查找所有可编辑节点
     * @param text 要输入的文字
     * @return 是否成功
     */
    fun performInputText(text: String): Boolean {
        return try {
            val rootNode = rootInActiveWindow ?: return false
            val focusedNode = findFocusedInput(rootNode)

            if (focusedNode != null) {
                val arguments = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                }
                val result = focusedNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
                if (focusedNode !== rootNode) focusedNode.recycle()
                result
            } else {
                // 没有找到focused输入框，尝试查找所有可编辑节点
                val inputNodes = findAllInputNodes(rootNode)
                if (inputNodes.isNotEmpty()) {
                    val targetNode = inputNodes.first()
                    val arguments = Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                    }
                    val result = targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
                    inputNodes.forEach { if (it !== rootNode) it.recycle() }
                    result
                } else {
                    Log.w(TAG, "未找到可输入的文本框")
                    false
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "输入文字失败", e)
            false
        }
    }

    /**
     * 按键操作
     * @param keyCode KeyEvent.KEYCODE_xxx
     * @return 是否成功
     */
    fun performKeyPress(keyCode: Int): Boolean {
        return try {
            when (keyCode) {
                KeyEvent.KEYCODE_BACK -> performGlobalAction(GLOBAL_ACTION_BACK)
                KeyEvent.KEYCODE_HOME -> performGlobalAction(GLOBAL_ACTION_HOME)
                KeyEvent.KEYCODE_APP_SWITCH -> performGlobalAction(GLOBAL_ACTION_RECENTS)
                KeyEvent.KEYCODE_POWER -> performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
                KeyEvent.KEYCODE_NOTIFICATION -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
                KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE -> {
                    // 音量键：优先用 AudioManager，失败再尝试 KeyEvent 注入
                    val ok = adjustVolume(keyCode)
                    if (!ok) {
                        Log.w(TAG, "AudioManager调节音量失败，尝试KeyEvent注入")
                        injectKeyEvent(keyCode)
                    } else {
                        true
                    }
                }
                else -> {
                    // 其他按键：尝试 KeyEvent 注入
                    Log.d(TAG, "尝试注入按键: $keyCode")
                    injectKeyEvent(keyCode)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "按键操作失败: $keyCode", e)
            false
        }
    }

    /**
     * 通过 AudioManager 调节音量
     * 需要 MODIFY_AUDIO_SETTINGS 权限（系统签名自动获得）
     */
    private fun adjustVolume(keyCode: Int): Boolean {
        return try {
            val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val direction = when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP -> AudioManager.ADJUST_RAISE
                KeyEvent.KEYCODE_VOLUME_DOWN -> AudioManager.ADJUST_LOWER
                KeyEvent.KEYCODE_VOLUME_MUTE -> AudioManager.ADJUST_MUTE
                else -> return false
            }
            // FLAG_SHOW_UI = 显示音量条，FLAG_PLAY_SOUND = 播放提示音
            audioManager.adjustVolume(direction, AudioManager.FLAG_SHOW_UI or AudioManager.FLAG_PLAY_SOUND)
            Log.d(TAG, "音量调节成功: keyCode=$keyCode, direction=$direction")
            true
        } catch (e: Exception) {
            Log.e(TAG, "AudioManager调节音量失败", e)
            false
        }
    }

    /**
     * 通过 InputManager 注入 KeyEvent
     * 需要 INJECT_EVENTS 权限（系统签名自动获得）
     */
    private fun injectKeyEvent(keyCode: Int): Boolean {
        return try {
            val inputManager = getSystemService(Context.INPUT_SERVICE) as InputManager
            val downTime = SystemClock.uptimeMillis()
            val now = downTime

            val downEvent = KeyEvent(
                downTime, now, KeyEvent.ACTION_DOWN, keyCode, 0
            )
            val upEvent = KeyEvent(
                downTime, now + 50, KeyEvent.ACTION_UP, keyCode, 0
            )

            val injectMethod = InputManager::class.java.getDeclaredMethod(
                "injectInputEvent",
                android.view.InputEvent::class.java,
                Int::class.java
            )
            injectMethod.invoke(inputManager, downEvent, 0)
            injectMethod.invoke(inputManager, upEvent, 0)

            Log.d(TAG, "KeyEvent注入成功: keyCode=$keyCode")
            true
        } catch (e: Exception) {
            Log.e(TAG, "KeyEvent注入失败: keyCode=$keyCode", e)
            false
        }
    }

    /**
     * 长按操作
     * @param x 屏幕X坐标
     * @param y 屏幕Y坐标
     * @param duration 长按时长（毫秒，默认500ms）
     * @return 是否成功
     */
    fun performLongPress(x: Float, y: Float, duration: Long = 500): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            performTapGestureApi24(x, y, duration)
        } else {
            performLongPressCompat(x, y)
        }
    }

    private fun performLongPressCompat(x: Float, y: Float): Boolean {
        Log.d(TAG, "performLongPressCompat: ($x, $y) API=${Build.VERSION.SDK_INT}")

        // 方案1: 注入MotionEvent
        if (injectLongPressMotionEvent(x, y)) {
            Log.d(TAG, "长按成功(MotionEvent注入)")
            return true
        }
        Log.w(TAG, "MotionEvent注入失败，降级到节点长按")

        // 方案2: 节点长按
        val root = rootInActiveWindow
        if (root == null) {
            Log.w(TAG, "rootInActiveWindow为null，无法执行节点长按")
            return false
        }
        val node = findBestNodeAtPoint(root, x, y)
        return if (node != null) {
            val result = node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)
            if (!result) {
                // 尝试父节点
                val parent = node.parent
                if (parent != null) {
                    val parentResult = parent.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)
                    parent.recycle()
                    parentResult
                } else {
                    false
                }
            } else {
                result
            }
        } else {
            false
        }
    }

    /**
     * 双指缩放（放大/缩小）
     * API 23 不支持手势缩放，仅系统签名设备可通过反射注入
     * @param centerX 缩放中心X
     * @param centerY 缩放中心Y
     * @param scale 缩放比例 (>1放大, <1缩小)
     * @return 是否成功
     */
    fun performPinch(centerX: Float, centerY: Float, scale: Float): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            performPinchGestureApi24(centerX, centerY, scale)
        } else {
            Log.w(TAG, "缩放操作需要 Android 7.0+ (API 24)")
            false
        }
    }

    @RequiresApi(Build.VERSION_CODES.N)
    private fun performPinchGestureApi24(centerX: Float, centerY: Float, scale: Float): Boolean {
        return try {
            val distance = 200f
            val path1 = Path().apply {
                moveTo(centerX - distance, centerY)
                lineTo(centerX - distance * scale, centerY)
            }
            val path2 = Path().apply {
                moveTo(centerX + distance, centerY)
                lineTo(centerX + distance * scale, centerY)
            }

            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path1, 0, 300))
                .addStroke(GestureDescription.StrokeDescription(path2, 0, 300))
                .build()
            dispatchGesture(gesture, null, null)
        } catch (e: Exception) {
            Log.e(TAG, "缩放操作失败", e)
            false
        }
    }

    // ===== MotionEvent 反射注入（系统签名设备可用） =====

    private fun injectTapMotionEvent(x: Float, y: Float): Boolean {
        return try {
            injectMotionEvent(MotionEvent.ACTION_DOWN, x, y)
            Thread.sleep(50)
            injectMotionEvent(MotionEvent.ACTION_UP, x, y)
        } catch (e: Exception) {
            false
        }
    }

    private fun injectSwipeMotionEvent(x1: Float, y1: Float, x2: Float, y2: Float): Boolean {
        return try {
            injectMotionEvent(MotionEvent.ACTION_DOWN, x1, y1)
            Thread.sleep(50)

            val steps = 10
            for (i in 1..steps) {
                val progress = i.toFloat() / steps
                val x = x1 + (x2 - x1) * progress
                val y = y1 + (y2 - y1) * progress
                injectMotionEvent(MotionEvent.ACTION_MOVE, x, y)
                Thread.sleep(30)
            }

            injectMotionEvent(MotionEvent.ACTION_UP, x2, y2)
        } catch (e: Exception) {
            false
        }
    }

    private fun injectLongPressMotionEvent(x: Float, y: Float): Boolean {
        return try {
            injectMotionEvent(MotionEvent.ACTION_DOWN, x, y)
            Thread.sleep(500)
            injectMotionEvent(MotionEvent.ACTION_UP, x, y)
        } catch (e: Exception) {
            false
        }
    }

    /**
     * 通过反射注入 MotionEvent
     * 需要 INJECT_EVENTS 权限（通常需要系统签名）
     * 在医院定制设备上通常可用
     *
     * 关键修复：必须设置 source=SOURCE_TOUCHSCREEN、pressure>0、toolType=FINGER
     * 否则 Android 输入系统会忽略该事件
     */
    private fun injectMotionEvent(action: Int, x: Float, y: Float): Boolean {
        return try {
            val inputManager = getSystemService(Context.INPUT_SERVICE) as InputManager
            val downTime = SystemClock.uptimeMillis()

            // 使用 PointerProperties + PointerCoords 构造完整的触摸事件
            val properties = MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }
            val coords = MotionEvent.PointerCoords().apply {
                this.x = x
                this.y = y
                pressure = 1.0f
                size = 1.0f
            }

            val event = MotionEvent.obtain(
                downTime,          // downTime
                downTime,          // eventTime
                action,            // action
                1,                 // pointerCount
                arrayOf(properties),
                arrayOf(coords),
                0,                 // metaState
                0,                 // buttonState
                1.0f,              // xPrecision
                1.0f,              // yPrecision
                0,                 // deviceId
                0,                 // edgeFlags
                InputDevice.SOURCE_TOUCHSCREEN,  // source ← 关键！标识为触摸屏事件
                0                  // flags
            )

            val injectMethod = InputManager::class.java.getDeclaredMethod(
                "injectInputEvent",
                android.view.InputEvent::class.java,
                Int::class.java
            )
            injectMethod.isAccessible = true
            val result = injectMethod.invoke(inputManager, event, 0) as? Boolean ?: false
            event.recycle()

            if (!result) {
                Log.w(TAG, "injectInputEvent返回false，可能权限不足: action=$action")
            }
            result
        } catch (e: NoSuchMethodException) {
            Log.e(TAG, "injectInputEvent方法不存在(可能是API版本不兼容)", e)
            false
        } catch (e: SecurityException) {
            Log.e(TAG, "无INJECT_EVENTS权限，无法注入事件", e)
            false
        } catch (e: Exception) {
            Log.e(TAG, "注入MotionEvent异常: action=$action, x=$x, y=$y", e)
            false
        }
    }

    // ===== 节点查找工具 =====

    /**
     * 查找指定坐标位置最合适的交互节点
     * 策略：先找最深层包含该坐标的节点，再向上找最近的可交互祖先
     */
    private fun findBestNodeAtPoint(root: AccessibilityNodeInfo, x: Float, y: Float): AccessibilityNodeInfo? {
        val deepest = findDeepestNodeAtPoint(root, x, y)
        if (deepest == null) {
            Log.d(TAG, "坐标($x,$y)未命中任何节点")
            return null
        }

        // 如果最深层节点本身可交互，直接返回
        if (deepest.isClickable || deepest.isLongClickable || deepest.isScrollable) {
            Log.d(TAG, "找到可交互节点: ${deepest.className} bounds=${getBoundsString(deepest)}")
            return deepest
        }

        // 向上查找最近的可交互祖先
        var parent: AccessibilityNodeInfo? = deepest.parent
        while (parent != null) {
            if (parent.isClickable || parent.isLongClickable || parent.isScrollable) {
                Log.d(TAG, "找到可交互祖先节点: ${parent.className} bounds=${getBoundsString(parent)}")
                if (deepest !== root) deepest.recycle()
                return parent
            }
            val next = parent.parent
            if (parent !== root) parent.recycle()
            parent = next
        }

        // 没有找到可交互节点，返回最深层节点（尝试直接 click）
        Log.d(TAG, "无可交互属性节点，返回最深层: ${deepest.className}")
        return deepest
    }

    /**
     * 递归查找包含指定坐标的最深层节点
     */
    private fun findDeepestNodeAtPoint(node: AccessibilityNodeInfo, x: Float, y: Float): AccessibilityNodeInfo? {
        val rect = Rect()
        node.getBoundsInScreen(rect)

        if (!rect.contains(x.toInt(), y.toInt())) {
            return null
        }

        // 优先查找子节点（更深层 = 更精确）
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findDeepestNodeAtPoint(child, x, y)
            if (found != null) {
                if (child !== found) child.recycle()
                return found
            }
            child.recycle()
        }

        // 没有子节点命中，返回当前节点
        return node
    }

    private fun getBoundsString(node: AccessibilityNodeInfo): String {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        return "[$rect.left,$rect.top,$rect.right,$rect.bottom]"
    }

    private fun findFocusedInput(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (root.isFocused && root.isEditable) return root

        for (i in 0 until root.childCount) {
            val child = root.getChild(i) ?: continue
            val found = findFocusedInput(child)
            if (found != null) return found
            child.recycle()
        }
        return null
    }

    private fun findAllInputNodes(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val results = mutableListOf<AccessibilityNodeInfo>()
        if (root.isEditable) results.add(root)

        for (i in 0 until root.childCount) {
            val child = root.getChild(i) ?: continue
            results.addAll(findAllInputNodes(child))
        }
        return results
    }

    /**
     * 获取当前界面UI树（用于远程端查看界面结构）
     */
    fun getCurrentUiTree(): String {
        val rootNode = rootInActiveWindow ?: return "{}"
        return buildUiTreeJson(rootNode)
    }

    private fun buildUiTreeJson(node: AccessibilityNodeInfo): String {
        val sb = StringBuilder()
        sb.append("{")
        sb.append("\"class\":\"${node.className}\"")
        sb.append(",\"text\":\"${node.text?.toString()?.replace("\"", "\\\"") ?: ""}\"")
        sb.append(",\"contentDesc\":\"${node.contentDescription?.toString()?.replace("\"", "\\\"") ?: ""}\"")
        sb.append(",\"clickable\":${node.isClickable}")
        sb.append(",\"editable\":${node.isEditable}")
        sb.append(",\"focused\":${node.isFocused}")

        val rect = Rect()
        node.getBoundsInScreen(rect)
        sb.append(",\"bounds\":[$rect.left,$rect.top,$rect.right,$rect.bottom]")

        if (node.childCount > 0) {
            sb.append(",\"children\":[")
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                if (i > 0) sb.append(",")
                sb.append(buildUiTreeJson(child))
                child.recycle()
            }
            sb.append("]")
        }
        sb.append("}")
        return sb.toString()
    }
}
