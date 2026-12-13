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
