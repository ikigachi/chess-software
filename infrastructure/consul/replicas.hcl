addresses {
  dns = "0.0.0.0"
}

recursors = ["127.0.0.11"]

dns_config {
  only_passing = true
}

services = [
  {
    name    = "game-service"
    id      = "game-service-replica"
    address = "game-service-replica"
    port    = 8081
    check = {
      http     = "http://game-service-replica:8081/health"
      interval = "5s"
      timeout  = "2s"
    }
  },
  {
    name    = "matches-service"
    id      = "matches-service-replica"
    address = "matches-service-replica"
    port    = 8085
    check = {
      http     = "http://matches-service-replica:8085/health"
      interval = "5s"
      timeout  = "2s"
    }
  }
]
