package com.vpnautoswitch.module.system

import android.content.Context
import android.provider.Settings
import com.vpnautoswitch.module.ModuleContract

/**
 * 暂停状态的持久化。
 *
 * 2.2.2 起用一个键存完整状态（`0` / `1|<到期毫秒>`）：一次写入到位，不会留下
 * 「暂停着但到期时刻还是上一次的」半状态。同时把值镜像回 2.2.x 的两个旧键，
 * 降级回旧版本时磁贴和通知仍能读出暂停状态。
 */
internal object PauseStore {

    fun read(ctx: Context): PauseState {
        val cr = ctx.contentResolver
        val raw = try {
            Settings.Secure.getString(cr, ModuleContract.PAUSED_STATE_KEY)
        } catch (t: Throwable) {
            null
        }
        PausePolicy.decode(raw)?.let { return it }
        // 读不到新键（旧版本模块写入、或新键写入失败）时兼容旧的两个键
        val paused = try {
            Settings.Secure.getInt(cr, ModuleContract.PAUSED_KEY, 0) == 1
        } catch (t: Throwable) {
            false
        }
        if (!paused) return PauseState(false, 0L)
        val until = try {
            Settings.Secure.getLong(cr, ModuleContract.PAUSED_UNTIL_KEY, 0L)
        } catch (t: Throwable) {
            0L
        }
        return PauseState(true, until.coerceAtLeast(0L))
    }

    /**
     * 写入暂停状态。
     *
     * @return 主键是否写入成功；旧键只是镜像，失败不影响结果
     */
    fun write(ctx: Context, state: PauseState): Boolean {
        val normalized = PauseState(
            paused = state.paused,
            until = if (state.paused) state.until.coerceAtLeast(0L) else 0L,
        )
        val ok = try {
            Settings.Secure.putString(
                ctx.contentResolver,
                ModuleContract.PAUSED_STATE_KEY,
                PausePolicy.encode(normalized),
            )
            true
        } catch (t: Throwable) {
            false
        }
        if (!ok) return false
        try {
            Settings.Secure.putInt(
                ctx.contentResolver,
                ModuleContract.PAUSED_KEY,
                if (normalized.paused) 1 else 0,
            )
            Settings.Secure.putLong(
                ctx.contentResolver,
                ModuleContract.PAUSED_UNTIL_KEY,
                normalized.until,
            )
        } catch (t: Throwable) {
            // 旧键只给降级兼容用，写不进去不影响本版本功能
        }
        return true
    }
}
