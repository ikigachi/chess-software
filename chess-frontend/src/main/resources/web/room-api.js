const isNonblankText = value => typeof value === 'string' && value.trim().length > 0;
const isParticipant = player => isNonblankText(player?.id) && isNonblankText(player?.name);
const isSquare = value => typeof value === 'string' && /^[a-h][1-8]$/.test(value);

export class RoomApi {
  #token;

  async loadAccountSession() {
    return this.#requestAccountSession('/api/session');
  }

  async registerAccount(username, password) {
    return this.#writeAccount('/api/accounts', 'POST', { username, password });
  }

  async login(username, password) {
    return this.#writeAccount('/api/session', 'POST', { username, password });
  }

  async logout() {
    return this.#writeAccount('/api/session', 'DELETE');
  }

  async deactivateAccount(password) {
    return this.#writeAccount('/api/accounts/current', 'DELETE', { password });
  }

  async #writeAccount(path, method, fields = {}) {
    if (!this.#token) await this.loadAccountSession();
    return this.#requestAccountSession(path, {
      method,
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ ...fields, token: this.#token })
    });
  }

  async #requestAccountSession(path, options) {
    const session = await this.#request(path, options);
    const validViewer = session.viewer === null || (typeof session.viewer?.id === 'string' && session.viewer.id &&
      typeof session.viewer?.name === 'string' && session.viewer.name.trim());
    if (typeof session.authenticated !== 'boolean' || typeof session.requiresLogin !== 'boolean' ||
        typeof session.token !== 'string' || !session.token || !validViewer ||
        (session.authenticated && (session.requiresLogin || !session.viewer))) {
      this.#token = undefined;
      throw new Error('The server returned an invalid account session. Check the session before continuing.');
    }
    return session;
  }

  async state() {
    return this.#requestRoomSnapshot('/api/state');
  }

  async loadMatchHistory() {
    const matches = await this.#request('/api/matches', {}, true);
    if (!matches.every(match => isNonblankText(match?.code) && isNonblankText(match.gameId) &&
      isNonblankText(match.createdAt) && Number.isFinite(Date.parse(match.createdAt)) &&
      isParticipant(match.white) && (match.black === null || isParticipant(match.black)))) {
      throw new Error('The server returned an invalid match history.');
    }
    return matches;
  }

  async loadSavedGame(match) {
    const game = await this.#request(`/games/${encodeURIComponent(match.code)}`);
    const room = game.room;
    if (game.id !== match.gameId || room?.code !== match.code || !Array.isArray(room.moves) ||
        !room.moves.every(move => isSquare(move?.from) && isSquare(move.to)) ||
        !game.pieces || typeof game.pieces !== 'object' || Array.isArray(game.pieces)) {
      throw new Error('The server returned a different or invalid saved game.');
    }
    const pieces = Object.entries(game.pieces);
    if (!pieces.every(([square, piece]) => isSquare(square) && typeof piece === 'string' &&
      /^(White|Black)(King|Queen|Rook|Bishop|Knight|Pawn)$/.test(piece))) {
      throw new Error('The server returned an invalid saved position.');
    }
    return { ...game, pieces: new Map(pieces) };
  }

  async loadPlayerProfile() {
    return this.#requestPlayerProfile();
  }

  async updatePlayerDisplayName(name) {
    if (!this.#token) await this.state();
    return this.#requestPlayerProfile({
      method: 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ name, token: this.#token })
    });
  }

  async #requestPlayerProfile(options) {
    const response = await this.#request('/api/profile', options);
    if (typeof response.profile?.id !== 'string' || !response.profile.id ||
        typeof response.profile?.name !== 'string' || !response.profile.name.trim()) {
      throw new Error('The server returned an invalid player profile.');
    }
    return response;
  }

  async action(action, fields = {}) {
    if (action === 'refresh') return this.state();
    if (!this.#token) await this.state();
    if (action === 'move' && !fields.code) throw new Error('Enter the room code.');
    if (action === 'leave') {
      return this.#requestRoomSnapshot('/api/rooms/view', {
        method: 'DELETE',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ token: this.#token })
      });
    }
    if (action === 'join') {
      return this.#requestRoomSnapshot('/api/rooms/participants', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ code: fields.code, name: fields.name, token: this.#token })
      });
    }
    if (action === 'duel') {
      await this.#request(`/api/stockfish/games/${encodeURIComponent(fields.code)}`, {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ name: fields.name, token: this.#token })
      });
      return this.state();
    }
    if (action === 'create' || action === 'move') {
      const path = action === 'create' ? '/games' : `/games/${encodeURIComponent(fields.code)}`;
      const body = action === 'create' ? { name: fields.name, operationKey: fields.operationKey, code: fields.code }
        : { from: fields.from, to: fields.to, promotion: fields.promotion };
      await this.#request(path, {
        method: action === 'create' ? 'POST' : 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ ...body, token: this.#token })
      });
      return this.state();
    }
    throw new Error('Unknown room action.');
  }

  async #requestRoomSnapshot(path, options) {
    const snapshot = await this.#request(path, options);
    return { ...snapshot, pieces: new Map(Object.entries(snapshot.pieces)) };
  }

  async #request(path, options = {}, expectsList = false) {
    let response;
    try {
      response = await fetch(path, { ...options, credentials: 'same-origin', signal: AbortSignal.timeout(8000) });
    } catch {
      throw new Error('Cannot reach the server. Check that it is running and try again.');
    }
    let snapshot;
    try {
      snapshot = await response.json();
      if (!snapshot || typeof snapshot !== 'object' || Array.isArray(snapshot) !== (response.ok && expectsList))
        throw new Error();
    } catch {
      throw new Error('The server returned an invalid JSON response.');
    }
    if (typeof snapshot.token === 'string' && snapshot.token) this.#token = snapshot.token;
    if (!response.ok) {
      if (response.status === 403 && !snapshot.token) this.#token = undefined;
      throw new ApiError(snapshot.message || 'The request could not be completed.', response.status);
    }
    return snapshot;
  }
}

export class ApiError extends Error {
  constructor(message, status) {
    super(message);
    this.status = status;
  }
}
