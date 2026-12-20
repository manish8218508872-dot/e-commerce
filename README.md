# e-commerce

## Inventory reservation integration check

Apply [schema.sql](schema.sql) to a local MySQL test database and download the
[MySQL Connector/J](https://dev.mysql.com/downloads/connector/j/) JAR. The check
adds sample products, stock, and orders to the test database on each run.

```bash
export MYSQL_JDBC_JAR=/path/to/mysql-connector-j.jar
export ECOMMERCE_TEST_URL=jdbc:mysql://127.0.0.1:3306/ecommerce_inventory_test
export ECOMMERCE_TEST_USER=your_local_test_user
read -rsp "MySQL test password: " ECOMMERCE_TEST_PASSWORD
export ECOMMERCE_TEST_PASSWORD

build_dir=$(mktemp -d)
find src/main/java src/test/java -name '*.java' -print0 |
  xargs -0 javac -cp "$MYSQL_JDBC_JAR" -d "$build_dir"
java -cp "$build_dir:$MYSQL_JDBC_JAR" com.manish.ecommerce.inventory.InventoryMysqlIntegration
```

The check covers rollback when the second SKU is unavailable, two buyers
racing for the last unit, and returning the unit once when the hold expires.
