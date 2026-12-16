# 개발 환경 배포

AWS Lightsail 서울 리전의 `todayit-dev` 인스턴스에서 Docker Compose로 백엔드를 실행한다. 인스턴스는 Ubuntu 24.04, 2 vCPU, RAM 2GB, SSD 60GB를 사용한다.

## 접속과 데이터

- Nginx는 Static IPv4의 80·443 포트에서 요청을 받고 TLS를 종료한다. 초기에는 단기 IP 인증서를 사용한다.
- SSH는 관리자 공인 IPv4와 Lightsail 브라우저 SSH에 허용한다. 공개키로 인증하고 root·비밀번호 로그인을 차단한다.
- PostgreSQL은 호스트의 `127.0.0.1:5432`에만 바인딩한다. API와 Redis는 Compose 네트워크에서 접근한다.
- 영속 데이터와 인증서는 `/opt/todayit/data`에 저장한다. 서버의 `compose/.env`는 권한을 `600`으로 제한한다. 레지스트리 토큰, SSH 개인키, AWS 키는 해당 서비스의 인증에 사용하고 Git에 저장하지 않는다.
- 서버에 2GB Swap을 구성한다. worker나 모니터링을 함께 실행할 때 메모리와 Swap 사용량을 확인한다.

## 배포와 확인

1. 기존 Lightsail 인스턴스와 Static IP를 Terraform에 가져온다. 적용 전에 교체·삭제 계획과 22·80·443 방화벽 규칙을 확인한다. Terraform 설정과 import 절차는 로컬의 `infra/terraform/aws-lightsail`에서 관리한다. 이 경로는 Git 추적에서 제외한다.
2. 서버에 Docker Engine과 Compose 플러그인을 설치한다. 최초 기동, TLS 전환과 자동 배포는 [Compose 운영 절차](compose/README.md)를 따른다.
3. HTTPS에서 프론트엔드 연결과 CORS를 확인한다. 재부팅 후 서비스 복구, 외부 포트 차단, 이미지 롤백을 검증한다.

[이미지 게시 워크플로](../.github/workflows/publish-dev-images.yml)는 `develop`의 API와 worker 이미지를 GHCR에 `dev`와 커밋 SHA 태그로 게시한다. 서버 타이머는 API만 자동으로 갱신한다.

## 백업

PostgreSQL은 매일 `pg_dump`로 백업하도록 구성하고 보관 개수와 디스크 사용량을 확인한다. 운영 전에는 별도 저장소에 백업 사본을 보관하고 복구를 시험한다.
