# Fawtara





## What Has Been Added So Far

### 1. Spring Boot Project Setup
- Spring Boot 3.3.5 running on Java 21
- Maven build configuration (`pom.xml`)
- Reactive web server using Spring WebFlux on port 8081
- Spring Boot Actuator for health checks at `/actuator/health`

### 2. PostgreSQL Database
- PostgreSQL 16 running via Docker
- HikariCP connection pool configured
- Database: `fawtara`, User: `fawtara`

### 3. Flyway Database Migrations
- Flyway configured to run migrations automatically on startup
- Migration file: `V1__create_invoices_table.sql`
- Creates two tables:
  - `invoices` : stores all invoice records with status tracking
  - `audit_log` : append-only log of every invoice status change

### 4. Invoice Entity
- `Invoice.java`: JPA entity mapped to the `invoices` table
- Fields: invoice UUID, invoice number, seller/buyer VATIN, 
  invoice type, issue date, amounts, tax category, status, timestamps

### 5. Invoice Repository
- `InvoiceRepository.java` : Spring Data JPA repository
- Query methods: find by UUID, find by tenant VATIN, find by status

### 6. Apache Kafka
- Kafka running via Docker 
- Kafka UI running at `localhost:8090`
- Producer configured in `application.yml`
- Topic used: `invoices.submitted`


### 8. Docker Compose (local development only)
- `docker-compose.yml` runs three services locally:
  - PostgreSQL 16 on port `5432`
  - Kafka on port `9092`
  - Kafka UI on port `8090`

