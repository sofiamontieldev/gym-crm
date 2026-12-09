
#!/bin/bash
# Hex avoids SQL quoting of a password supplied via Compose.
workload_password_hex=$(printf '%s' "$WORKLOAD_DB_PASSWORD" | od -An -v -tx1 | tr -d ' \n')
mysql --protocol=socket -uroot -p"$MYSQL_ROOT_PASSWORD" <<SQL
CREATE DATABASE IF NOT EXISTS gym_workload;
SET @workload_password = QUOTE(CONVERT(UNHEX('$workload_password_hex') USING utf8mb4));
SET @create_account = CONCAT('CREATE USER IF NOT EXISTS ''gym_workload''@''%'' IDENTIFIED BY ', @workload_password);
PREPARE workload_account FROM @create_account;
EXECUTE workload_account;
DEALLOCATE PREPARE workload_account;
GRANT ALL ON gym_workload.* TO 'gym_workload'@'%';
SQL
