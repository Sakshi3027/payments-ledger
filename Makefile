.PHONY: test build up down alerts-test dashboard

test:
	./gradlew test

build:
	./gradlew build

# the ledger, postgres, kafka, prometheus and grafana
up:
	docker compose up -d --build

down:
	docker compose down -v

# promtool checks the alert rules and runs their unit tests
alerts-test:
	docker run --rm --entrypoint promtool -v $(CURDIR)/deploy:/d -w /d prom/prometheus:v3.1.0 check rules alerts.yml
	docker run --rm --entrypoint promtool -v $(CURDIR)/deploy:/d -w /d prom/prometheus:v3.1.0 test rules alerts_test.yml

# regenerate the grafana dashboard json from deploy/grafana/gen.py
dashboard:
	python3 deploy/grafana/gen.py
