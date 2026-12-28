<div align="center">

<img src="logo.svg" width="120" alt="Logo do H Files">

# H Files

**Gerenciador de arquivos para Android, 100% offline, leve e sem rastreio.**

![Licença GPL-3.0](https://img.shields.io/badge/licen%C3%A7a-GPL--3.0-blue)
![Android](https://img.shields.io/badge/Android-8.0%2B-green)
![Sem internet](https://img.shields.io/badge/sem%20internet-offline-orange)
![Sem rastreio](https://img.shields.io/badge/sem%20rastreio-privacidade-brightgreen)

</div>

---

O **H Files** é um gerenciador de arquivos completo para Android que funciona **sem internet**: o aplicativo não tem permissão de rede, não tem conta, não tem anúncios e não rastreia você. Seus arquivos ficam só no seu celular.

## ✨ Recursos

- 📁 Navegar pelas pastas do celular, com busca, recentes, favoritos e fixados
- 🗑️ Lixeira de verdade, com restauração
- ✂️ Copiar, mover, renomear e excluir (sempre com confirmação)
- ↩️ Desfazer a última ação
- 🗜️ Compactar e extrair **ZIP** e **7z**, com senha opcional
- 📦 Extrair **tar** e **tar.gz**
- 👁️ Visualizador interno de foto, vídeo, áudio, texto, PDF e HTML
- 📊 Análise de armazenamento, mostrando o que ocupa espaço de verdade
- 🌓 Tema claro e escuro seguindo o tema do celular
- 🫧 Visual em vidro líquido, com barra inferior em pílula que acompanha o dedo

## 🔒 Privacidade

- **Sem permissão de INTERNET** no manifesto: o Android impede o aplicativo de acessar a rede.
- Sem conta, sem anúncios, sem rastreio, sem coleta de dados.
- Para funcionar como gerenciador completo, o H Files pede o **acesso a todos os arquivos**, concedido por você nas Configurações do Android. Sem internet, nada sai do aparelho.

## 📲 Como instalar

Por enquanto, a instalação é pelo APK por fora das lojas:

1. Baixe o APK mais recente na aba **Releases** deste repositório (versão atual: **v2.9**).
2. Permita a instalação de aplicativos de fontes desconhecidas, se o Android pedir.
3. Instale e conceda o acesso a todos os arquivos quando o aplicativo pedir.

> A publicação no F-Droid está nos planos. Quando entrar, a instalação e as atualizações serão por lá.

**SHA-256 do APK v2.9:** `11e4354f4bcfccd33524d0e8f26b26fb8b4205f073329f518ca2b9941d4911d7`

## 🛠️ Como compilar

Requer **JDK 17** e **Android SDK** (platform 34). Com Gradle:

```bash
gradle assembleRelease
```

O APK de release sai sem assinatura; assine com a sua chave para distribuir.

## 📄 Licença

Este projeto é livre, sob a licença [GPL-3.0](LICENSE). Você pode usar, estudar, modificar e compartilhar, mantendo a mesma licença.
