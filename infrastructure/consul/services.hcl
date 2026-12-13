services = [
  {
    name    = "game-service"
    address = "game-service"
    port    = 8081
    check = {
      http     = "http://game-service:8081/health"
      interval = "5s"
      timeout  = "2s"
    }
  },
  {
    name    = "player-service"
    address = "player-service"
    port    = 8082
    check = {
      http     = "http://player-service:8082/health"
      interval = "5s"
      timeout  = "2s"
    }
  },
  {
    name    = "register-service"
    address = "register-service"
    port    = 8083
    check = {
      http     = "http://register-service:8083/health"
      interval = "5s"
      timeout  = "2s"
    }
  },
  {
    name    = "authentication-service"
    address = "authentication-service"
    port    = 8084
    check = {
      http     = "http://authentication-service:8084/health"
      interval = "5s"
      timeout  = "2s"
    }
  },
  {
    name    = "matches-service"
    address = "matches-service"
    port    = 8085
    check = {
      http     = "http://matches-service:8085/health"
      interval = "5s"
      timeout  = "2s"
    }
  }
]
