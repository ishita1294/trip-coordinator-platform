// Rewrite navigation only. Missing assets and API errors must retain their real status.
function handler(event) {
    var request = event.request;
    var lastSegment = request.uri.substring(request.uri.lastIndexOf('/') + 1);
    if (request.uri === '/' || lastSegment.indexOf('.') === -1) {
        request.uri = '/index.html';
    }
    return request;
}
