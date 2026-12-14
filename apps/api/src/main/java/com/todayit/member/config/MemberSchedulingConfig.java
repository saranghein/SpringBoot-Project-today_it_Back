package com.todayit.member.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** 회원 데이터 정리 작업의 스케줄링을 활성화한다. */
@Configuration
@EnableScheduling
public class MemberSchedulingConfig {}
