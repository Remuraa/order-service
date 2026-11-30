-- Uma única linha, usada como trava de liderança do OutboxRelay: só quem a segura publica.
-- Sem isso, duas instâncias enviariam lotes diferentes ao mesmo tempo e inverteriam
-- a ordem dos eventos de um mesmo pedido.
CREATE TABLE outbox_relay_lock
(
    id INT PRIMARY KEY
) ENGINE = InnoDB;

INSERT INTO outbox_relay_lock (id) VALUES (1);
