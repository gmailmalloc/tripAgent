package trip.infrastructure.persistence;

import java.sql.SQLException;

/**
 * 仅存在于 JDBC 适配器内部，事务退出时还原原始 SQL 错误。
 */
final class JdbcFailure extends RuntimeException {
    JdbcFailure(SQLException cause) { super(cause); }

    /**
     * 在事务边界取回原始异常，保留数据库错误码和诊断信息。
     */
    SQLException getSql() { return (SQLException) getCause(); }
}
