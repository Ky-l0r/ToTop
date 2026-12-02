package com.totop.app.data.repo

import com.totop.app.data.local.AppDatabase
import com.totop.app.data.local.dao.SubjectKpointStat
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 复习资料取材专用的只读查询。
 *
 * 从 [MistakeRepository] 拆出来不是分层洁癖：后者已经接近 detekt 的函数数量阈值，
 * 而“按科目去重计数”“按知识点统计错题证据”只服务复习资料，
 * 混在通用错题仓库里会让任何一次错题改动都背上复习逻辑。
 */
@Singleton
class ReviewSourceRepository
    @Inject
    constructor(
        private val database: AppDatabase,
    ) {
        private var dispatcher: CoroutineDispatcher = Dispatchers.IO

        internal fun withDispatcher(dispatcher: CoroutineDispatcher): ReviewSourceRepository {
            this.dispatcher = dispatcher
            return this
        }

        /** 本科目按 questionId 去重后的错题道数。 */
        suspend fun countDistinctMistakes(subject: String): Int =
            withContext(dispatcher) {
                database.mistakeDao().countDistinctBySubject(subject)
            }

        /** 本科目有错题证据的知识点统计。 */
        suspend fun kpointStats(subject: String): List<SubjectKpointStat> =
            withContext(dispatcher) {
                database.mistakeDao().kpointStatsBySubject(subject)
            }
    }
