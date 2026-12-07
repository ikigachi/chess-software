const CREATION_KEY = 'regalia.pending-creation';

export class RoomActions {
  #service;
  #performing = false;
  #synchronizing = false;
  #actionVersion = 0;
  #syncFailed = false;
  #creationStorage;
  #pendingCreation;
  #creationUnreadable = false;

  constructor(service, creationStorage) {
    this.#service = service;
    this.#creationStorage = creationStorage;
    try {
      const saved = creationStorage?.getItem(CREATION_KEY);
      if (saved != null) {
        const request = JSON.parse(saved);
        if (typeof request?.name !== 'string' || !request.name.trim() ||
            typeof request.playerId !== 'string' || !request.playerId ||
            (request.action !== undefined && request.action !== 'duel') ||
            typeof request.operationKey !== 'string' || !request.operationKey.trim() || request.operationKey.length > 128 ||
            typeof request.code !== 'string' || !/^[A-Z0-9_-]{1,30}$/.test(request.code)) throw new Error();
        this.#pendingCreation = request;
      }
    } catch { this.#creationUnreadable = true; }
  }

  get pendingCreation() {
    if (this.#creationUnreadable) return { unreadable: true };
    const request = this.#pendingCreation;
    return request ? { name: request.name, playerId: request.playerId } : undefined;
  }

  discardCreationRetry() {
    if (this.#performing) return false;
    try { this.#creationStorage?.removeItem(CREATION_KEY); }
    catch { throw new Error('Cannot discard the saved retry. Check browser session storage and try again.'); }
    this.#pendingCreation = undefined;
    this.#creationUnreadable = false;
    this.#actionVersion++;
    return true;
  }

  async load() {
    return this.#service.state();
  }

  async loadMatchHistory() {
    return this.#performOperation(() => this.#service.loadMatchHistory());
  }

  async loadSavedGame(match) {
    return this.#performOperation(() => this.#service.loadSavedGame(match));
  }

  async loadAccountSession() {
    return this.#performOperation(() => this.#service.loadAccountSession());
  }

  async registerAccount(username, password) {
    return this.#performOperation(() => this.#service.registerAccount(username, password));
  }

  async login(username, password) {
    return this.#performOperation(() => this.#service.login(username, password));
  }

  async logout() {
    return this.#performOperation(() => this.#service.logout());
  }

  async deactivateAccount(password) {
    return this.#performOperation(() => this.#service.deactivateAccount(password));
  }

  async perform(action, fields = {}) {
    return this.#performOperation(() => action === 'create' || action === 'duel'
      ? this.#createRoom(action, fields) : this.#service.action(action, fields));
  }

  async #createRoom(action, fields) {
    if (this.#creationUnreadable) throw new Error('Discard the unreadable retry before creating another room.');
    const current = await this.#service.state();
    const playerId = current?.viewer?.id;
    if (typeof playerId !== 'string' || !playerId) throw new Error('Check your player session before creating a room.');
    if (this.#pendingCreation && this.#pendingCreation.playerId !== playerId) {
      const error = new Error('This creation belongs to another player. Check your session before continuing.');
      error.requiresSessionCheck = true;
      throw error;
    }
    if (!this.#pendingCreation) {
      if (typeof fields.name !== 'string' || !fields.name.trim()) throw new Error('Enter your name before creating a room.');
      const operationKey = crypto.randomUUID();
      const request = { name: fields.name, playerId, operationKey, code: operationKey.slice(0, 6).toUpperCase() };
      if (action === 'duel') request.action = action;
      try { this.#creationStorage.setItem(CREATION_KEY, JSON.stringify(request)); }
      catch { throw new Error('Cannot save the room request in this tab. Check browser session storage before creating a room.'); }
      this.#pendingCreation = request;
    }
    const request = this.#pendingCreation;
    const next = await this.#service.action(request.action ?? 'create',
      { name: request.name, operationKey: request.operationKey, code: request.code });
    if (next?.room?.code !== request.code || next.viewer?.id !== playerId || next.room.white?.id !== playerId)
      throw new Error('The room creation could not be confirmed. Retry the same creation before starting another.');
    if (request.action === 'duel' && next.room.black?.id !== 'stockfish')
      throw new Error('The Stockfish opponent could not be confirmed. Retry the same duel.');
    this.#clearConfirmedCreation();
    return next;
  }

  #clearConfirmedCreation() {
    try { this.#creationStorage.removeItem(CREATION_KEY); }
    catch { throw new Error('The room is saved, but its retry could not be cleared. Check browser session storage.'); }
    this.#pendingCreation = undefined;
  }

  async loadPlayerProfile() {
    return this.#performOperation(() => this.#service.loadPlayerProfile());
  }

  async updatePlayerDisplayName(name) {
    return this.#performOperation(() => this.#service.updatePlayerDisplayName(name));
  }

  async #performOperation(operation) {
    if (this.#performing) return;
    this.#performing = true;
    this.#actionVersion++;
    this.#syncFailed = false;
    try {
      return await operation();
    } finally {
      this.#performing = false;
    }
  }

  async recoverAfter(action) {
    if (action !== 'move' && action !== 'create' && action !== 'duel') return;
    try {
      return await this.load();
    } catch {}
  }

  async synchronize(current) {
    if (this.#performing || this.#synchronizing || !current?.room) return;
    const version = this.#actionVersion;
    this.#synchronizing = true;
    try {
      const next = await this.load();
      if (this.#performing || version !== this.#actionVersion) return;
      const recovered = this.#syncFailed;
      this.#syncFailed = false;
      if (stateKey(next) !== stateKey(current)) return { snapshot: next };
      if (presenceChanged(current.presence, next.presence)) return { snapshot: next, presenceOnly: true };
      if (recovered) return { recovered: true };
    } catch (error) {
      if (this.#performing || version !== this.#actionVersion) return;
      this.#syncFailed = true;
      throw error;
    } finally {
      this.#synchronizing = false;
    }
  }
}

function stateKey(state) {
  return JSON.stringify([state.viewer, state.room, [...state.pieces].sort()]);
}

function presenceChanged(previous, current) {
  return previous?.whiteConnected !== current?.whiteConnected || previous?.blackConnected !== current?.blackConnected;
}
