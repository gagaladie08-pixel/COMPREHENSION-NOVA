# COMPREHENSION-NOVA

Dépôt de travail pour intégrer NovaStats dans GagMusic, qui reste l'application Android hôte.

| Chemin | Rôle |
|---|---|
| `GagMusic/` | Projet Android fusionné : application GagMusic et module bibliothèque Stats |
| `NovaStats/` | Sources originales NovaStats utilisées pour le module Stats |
| `nova_backup_20260707_1500.json` | Export utilisateur NovaStats, à importer manuellement dans Stats après installation de l'APK fusionné |
| `DEBUT` | Notes de conception et cahier des charges |

Les clés présentes dans le fichier de conception ont été retirées du contenu courant. Comme elles figuraient dans l'historique Git, les clés réelles doivent aussi être révoquées/renouvelées par leur propriétaire; l'effacement dans le fichier courant ne nettoie pas les anciens commits.

Le build fusionné est vérifié par le workflow CI et reste un artefact privé. Aucune release publique n'est créée automatiquement.
