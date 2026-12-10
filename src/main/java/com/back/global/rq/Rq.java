package com.back.global.rq;

import com.back.domain.member.member.entity.Member;
import com.back.domain.member.member.service.MemberService;
import com.back.global.exception.ServiceException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
// import org.springframework.web.context.annotation.RequestScope;

import java.util.Arrays;
import java.util.Optional;

@Component
// @RequestScope :  Rq는 HttpServletRequest (요청당 1개만 존재)를 다룸
// -> Rq를 요청에 상관없이 1개만 존재하게 하면 HttpServletRequest 객체는 프록시 모드로 작동
@RequiredArgsConstructor
public class Rq {
    private final MemberService memberService;
    private final HttpServletRequest req;
    private final HttpServletResponse resp;

    public Member getActor() {
        String apiKey;
        String headerAuthorization = getHeader("Authorization", "");

        if (!headerAuthorization.isBlank()) {
            if(!headerAuthorization.startsWith("Bearer ")) throw new ServiceException("401-2", "Authorization 헤더가 Bearer 형식이 아닙니다.");
            apiKey = headerAuthorization.substring("Bearer ".length()).trim();
        }else{
            apiKey = getCookieValue("apiKey", "");
        }

        if(apiKey.isBlank()) throw new ServiceException("401-1", "로그인 후 이용해주세요.");

        Member member = memberService
                .findByApiKey(apiKey)
                .orElseThrow(() -> new ServiceException("401-3" , "API 키가 유효하지 않습니다."));

        return member;
    }

    private String getHeader(String name, String defaultValue) {
        return Optional
                .ofNullable(req.getHeader(name))
                .filter(headerValue -> !headerValue.isBlank())
                .orElse(defaultValue);
    }


    public String getCookieValue(String name, String defaultValue) {
        return Arrays.stream(Optional.ofNullable(req.getCookies()).orElse(new Cookie[0]))
                .filter(cookie -> name.equals(cookie.getName()))
                .map(Cookie::getValue)
                .filter(value -> value != null && !value.isBlank())
                .findFirst()
                .orElse(defaultValue);
    }
    public void setCookie(String name, String value) {
        if (value == null) value = "";

        Cookie cookie = new Cookie(name, value);
        cookie.setPath("/");
        cookie.setHttpOnly(true);

        // 값이 없다면 해당 쿠키변수를 삭제하라는 뜻
        if (value.isBlank()) {
            cookie.setMaxAge(0);
        }

        resp.addCookie(cookie);
    }

    public void deleteCookie(String name) {
        setCookie(name, null);
    }
}