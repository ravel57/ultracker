package ru.ravel.ultasker.web

import io.swagger.v3.oas.annotations.Hidden
import org.springframework.stereotype.Controller
import org.springframework.web.bind.annotation.GetMapping

/**
 * Forwards SPA client-side routes to the compiled static index.html built by frontend/build_front.sh.
 */
@Hidden
@Controller
class SpaForwardController {

    @GetMapping(
        value = [
            "/login",
            "/search",
            "/settings",
            "/workspace/settings",
            "/invitations/{token}",
            "/projects/{projectId}/boards",
            "/projects/{projectId}/boards/{boardId}",
            "/projects/{projectId}/canvases",
            "/projects/{projectId}/canvases/{canvasId}",
            "/projects/{projectId}/settings",
            "/issues/{issueKey}",
            "/error/{code}"
        ]
    )
    fun forwardToSpa(): String = "forward:/index.html"
}
