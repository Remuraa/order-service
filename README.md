# Order Service

Microsserviço de pedidos - um projeto de estudos sobre microsserviços

## Stack

Java 25 · Spring Boot 4.1 · Maven · Spring Web MVC · Spring Data JPA · MySQL 8.4 · Flyway · Bean Validation · Lombok · Actuator

## Estrutura

```
src/main/java/com/estudos/orderservice
├── domain/        # Entidades JPA (Order, OrderItem) e regras de status (OrderStatus)
├── repository/    # Spring Data JPA
├── service/       # Casos de uso / transações
├── web/           # Controller REST e DTOs (records)
└── exception/     # Exceções de negócio e handler global (Problem Details, RFC 9457)
src/main/resources
├── application.yml
└── db/migration/  # Scripts Flyway (V1__..., V2__...)
```

## Como executar

**Pré-requisitos:** Docker. Para rodar fora do Docker, também JDK 25.

O serviço usa o MySQL compartilhado (container `mysql`, porta **3306**) com um database próprio, `order_db`. Esse MySQL precisa estar rodando antes.

Configure as variáveis copiando o modelo e preenchendo as credenciais do banco:

```bash
cp .env.example .env   # preencha DB_USERNAME e DB_PASSWORD
```

O `.env` é lido pela aplicação (`spring.config.import`) e pelo Docker Compose (`env_file`), e não vai para o git.

Serviço em container (entra na rede `mysql_default` do MySQL compartilhado):

```bash
docker compose --profile app up -d --build
```

Aplicação local (bom para desenvolver/debugar), conectando em `localhost:3306`:

```bash
./mvnw spring-boot:run     # ou: mvn spring-boot:run
```

A aplicação sobe em `http://localhost:8081`. Documentação da API (Swagger UI): `http://localhost:8081/swagger-ui.html` - JSON do OpenAPI em `/v3/api-docs`.

Variáveis (no `.env` ou como variáveis de ambiente, que têm prioridade): `SERVER_PORT`, `SWAGGER_ENABLED`, `DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_USERNAME`, `DB_PASSWORD`, `KAFKA_BOOTSTRAP_SERVERS` (padrão `localhost:9092`; no Docker é `kafka:29092`), `KAFKA_TOPIC_ORDER_EVENTS` (padrão `order-events`).

### Eventos no Kafka (Transactional Outbox)

A cada pedido criado ou status alterado, um evento JSON é publicado no tópico `order-events` (criado automaticamente na subida, 3 partições). A chave da mensagem é o id do pedido, então os eventos de um mesmo pedido mantêm a ordem.

A publicação usa o padrão **Transactional Outbox**:

1. O `OrderService` grava o pedido **e** o evento (tabela `outbox_events`) na mesma transação. Ou os dois são gravados, ou nenhum.
2. O `OutboxRelay` lê os eventos pendentes a cada 1s (só uma instância por vez, com trava de liderança na tabela `outbox_relay_lock`, o que preserva a ordem por pedido), envia ao Kafka e marca `published_at`.
3. Se o Kafka estiver fora, o pedido é gravado normalmente e o evento fica pendente (`attempts` e `last_error` registram as falhas). O envio é retomado sozinho quando o broker volta. O relay para no primeiro erro, para não publicar eventos mais novos antes dos mais antigos.
4. Eventos publicados há mais de 7 dias são apagados todo dia às 03:00.

A entrega é **pelo menos uma vez**: em caso raro (envio ok, mas falha ao marcar no banco) o evento é reenviado. Consumidores devem deduplicar pelo header `eventId`.

### Kubernetes e load balancer

O tráfego entra pelo Envoy Gateway (Gateway API), que distribui as requisições entre os pods com *least request*. Só `/api/v1/orders` é exposto.

```bash
# uma vez por cluster
kubectl apply --server-side -f https://github.com/envoyproxy/gateway/releases/download/v1.10.0/install.yaml
kubectl wait --timeout=5m -n envoy-gateway-system deployment/envoy-gateway --for=condition=Available
kubectl apply -f ../infra/k8s/gatewayclass.yaml

# infra compartilhada: MySQL e Kafka no namespace infra (precisa do ../infra/k8s/mysql-secret.env)
kubectl apply -k ../infra/k8s
# namespace apps e o Gateway único dos serviços (porta 32001)
kubectl apply -k ../infra/k8s/apps

# aplicação (precisa do k8s/secret.env)
kubectl apply -k k8s

# no minikube, em outro terminal, para o Gateway receber um IP
minikube tunnel
kubectl -n apps get gateway apps   # coluna ADDRESS
```

Testes:

```bash
mvn verify
```

## API

| Método | Rota                            | Descrição                                  |
|--------|---------------------------------|--------------------------------------------|
| POST   | `/api/v1/orders`                | Cria um pedido (status inicial `PENDING`)  |
| GET    | `/api/v1/orders`                | Lista paginada (`?status=&page=&size=&sort=`) |
| GET    | `/api/v1/orders/{id}`           | Busca um pedido pelo ID                    |
| PATCH  | `/api/v1/orders/{id}/status`    | Atualiza o status                          |
| GET    | `/actuator/health`              | Health check (`/liveness`, `/readiness`)   |

### Exemplos

```bash
# Criar
curl -i -X POST localhost:8081/api/v1/orders -H 'Content-Type: application/json' -d '{
  "customerId": 1,
  "items": [
    {"productId": 10, "quantity": 2, "unitPrice": 15.50},
    {"productId": 20, "quantity": 1, "unitPrice": 9.00}
  ]
}'

# Listar (filtrando por status)
curl 'localhost:8081/api/v1/orders?status=PENDING&page=0&size=10'

# Buscar por ID
curl localhost:8081/api/v1/orders/1

# Atualizar status
curl -X PATCH localhost:8081/api/v1/orders/1/status -H 'Content-Type: application/json' -d '{"status":"CONFIRMED"}'
```

### Ciclo de vida do status

```
PENDING ──► CONFIRMED ──► SHIPPED ──► DELIVERED
   │            │
   └────────────┴──► CANCELLED
```

Transições fora desse fluxo retornam **422**. Pedido inexistente → **404**. Payload inválido → **400** com o campo `errors`. Alteração concorrente (lock otimista via `@Version`) → **409**.

