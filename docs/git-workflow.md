# Flujo de trabajo Git — Tello Mission Control Hub

## 1. Ramas

| Rama | Propietario | Uso |
| --- | --- | --- |
| `main` | Ambos | Rama estable. Solo recibe merges mediante pull request. |
| `HH` | Hugo | Trabajo diario de Hugo. |
| `juan` | Juan | Trabajo diario de Juan. |

No se trabaja directamente sobre `main`. Tampoco se hace push directo a `main`.

La antigua rama `develop` queda fuera del flujo acordado. Puede eliminarse
cuando ambos confirmeis que no se va a usar.

## 2. Reglas de integracion

1. Cada uno hace commits en su rama personal (`HH` o `juan`).
2. Para integrar cambios se abre un pull request de la rama personal hacia `main`.
3. El otro programador revisa y aprueba el PR.
4. `main` solo avanza con merges de PR aprobados.
5. No se hace force-push sobre `main`.
6. No se suben secretos, contraseñas, certificados ni ficheros de configuracion local.
7. Antes de abrir un PR, la rama personal debe estar actualizada con `main`.

## 3. Flujo diario

Actualizar la rama personal:

```bash
git switch HH
git fetch origin
git merge origin/main
```

Trabajar y commitear:

```bash
git status
git add .
git commit -m "feat(server): descripcion breve"
git push origin HH
```

Abrir el pull request en GitHub:

- Origen: `HH`
- Destino: `main`
- Revisor: Juan
- Descripcion: que se ha hecho, como se ha probado y que queda pendiente.

Despues del merge, sincronizar:

```bash
git switch main
git pull origin main
git switch HH
git merge main
```

## 4. Revision de PR

El revisor comprueba:

- El proyecto compila con `./gradlew clean build`.
- No se ha modificado `main` directamente.
- Los cambios respetan la estructura de paquetes y el contrato de `docs/protocol.md`.
- No hay credenciales, tokens ni rutas locales en el diff.
- La documentacion se actualiza si cambia el contrato o la arquitectura.
- El PR tiene un alcance pequeno y coherente.

No se aprueba un PR con conflictos sin resolver ni con la build rota.

## 5. Convencion de commits

Formato:

```text
tipo(ambito): descripcion breve en imperativo
```

Tipos:

| Tipo | Uso |
| --- | --- |
| `feat` | Nueva funcionalidad. |
| `fix` | Correccion de un error. |
| `docs` | Solo documentacion. |
| `test` | Pruebas. |
| `refactor` | Cambio interno sin alterar comportamiento. |
| `chore` | Configuracion, dependencias o tareas de mantenimiento. |

Ejemplos:

```text
chore: estructura gradle multi-modulo
feat(shared): modelos y contrato de protocolo
docs: arquitectura, protocolo y flujo git
fix(queue): liberar turno al desconectarse el piloto
```

## 6. Proteccion de `main` en GitHub

La proteccion se configura en GitHub, no en el repositorio local:

1. Settings → Branches → Add branch ruleset.
2. Target: `main`.
3. Activar:
   - Require a pull request before merging.
   - Require approvals: 1.
   - Dismiss stale pull request approvals when new commits are pushed.
   - Require conversation resolution before merging.
   - Block force pushes.
   - Restrict deletions.
4. Cuando exista CI, marcar la build como status check obligatorio.

Mientras no haya CI, la comprobacion `./gradlew clean build` se ejecuta a mano
antes de pedir revision.

## 7. Conflictos

1. Actualizar `main` en local.
2. Traer `main` a la rama personal.
3. Resolver los conflictos en local.
4. Compilar y probar.
5. Hacer commit de la resolucion y push.
6. Pedir de nuevo la revision si el PR ya estaba abierto.

No se resuelven conflictos directamente en la interfaz de GitHub si afectan a
codigo o al contrato del protocolo.

## 8. Estado de la Fase 1

- Rama de trabajo: `HH`.
- `main` contiene el estado inicial del repositorio.
- `develop` no forma parte del flujo.
- El primer PR de la Fase 1 integra la estructura Gradle, los modelos, el
  protocolo y esta documentacion.
