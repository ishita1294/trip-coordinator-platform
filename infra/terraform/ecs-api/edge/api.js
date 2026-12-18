// The browser uses /api; Spring controllers use /me, /trips, etc.
function handler(event) {
    var request = event.request;
    request.uri = request.uri === '/api' ? '/' : request.uri.slice(4);
    return request;
}
