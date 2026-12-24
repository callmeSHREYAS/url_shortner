docker compose --profile admin config --quiet
docker compose up -d --wait db1 db2 db3
docker compose run --rm cluster init
docker compose up -d --wait router1 router2 router3 router4 router5 sentinel-3 zookeeper1
docker compose run --rm --build migrate
docker compose up -d --build --wait