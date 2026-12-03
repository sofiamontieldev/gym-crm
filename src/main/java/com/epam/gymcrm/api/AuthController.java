package com.epam.gymcrm.api;

import com.epam.gymcrm.api.dto.ApiDtos;
import com.epam.gymcrm.security.ApiAccessService;
import com.epam.gymcrm.security.JwtToken;
import com.epam.gymcrm.service.AuthenticationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.ResponseStatus;

@RestController
@RequestMapping("/api/v1/auth")
@Tag(name = "Authentication")
public class AuthController {

    private final AuthenticationService authenticationService;
    private final ApiAccessService access;

    public AuthController(AuthenticationService authenticationService, ApiAccessService access) {
        this.authenticationService = authenticationService;
        this.access = access;
    }

    @PostMapping("/login")
    @Operation(summary = "Authenticate username and password and issue a JWT")
    public ResponseEntity<ApiDtos.TokenResponse> login(
            @Valid @RequestBody ApiDtos.LoginRequest request) {
        JwtToken token = authenticationService.login(request.username(), request.password());
        ApiDtos.TokenResponse response = new ApiDtos.TokenResponse(
                token.value(), "Bearer", token.expiresInSeconds());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(response);
    }

    @PutMapping("/password")
    @SecurityRequirement(name = "bearerAuth")
    @Operation(summary = "Change the authenticated user's password")
    public ApiDtos.MessageResponse changePassword(
            Authentication authentication,
            @Valid @RequestBody ApiDtos.PasswordChangeRequest request) {

        access.requireActiveSelf(authentication, request.username());
        authenticationService.changePassword(
                request.username(), request.oldPassword(), request.newPassword());
        return new ApiDtos.MessageResponse("Password changed");
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @SecurityRequirement(name = "bearerAuth")
    @Operation(summary = "Invalidate every token previously issued to the authenticated user")
    public void logout(Authentication authentication) {
        access.requireActive(authentication);
        authenticationService.logout(authentication.getName());
    }
}
