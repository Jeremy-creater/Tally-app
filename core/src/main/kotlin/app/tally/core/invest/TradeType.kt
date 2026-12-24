package app.tally.core.invest

/** 交易类型：买入、卖出、分红（份额分红，只加数量）、期初持仓（只记总成本和数量，不记成交价）、现金分红（只记到账金额）。 */
enum class TradeType { BUY, SELL, DIVIDEND, OPENING, CASH_DIVIDEND }
