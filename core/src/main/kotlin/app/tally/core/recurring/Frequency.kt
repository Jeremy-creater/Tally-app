package app.tally.core.recurring

/** 周期账多久记一次。数据库和备份里存名字，改名要写升级脚本。 */
enum class Frequency { WEEKLY, MONTHLY, YEARLY }
