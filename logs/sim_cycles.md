# Execution cycles

<<<<<<< HEAD
## test_model_sweep_20261212_234639_lCdqR6
=======
## test_model_sweep_20261212_010318_CZjNSb
>>>>>>> 0e59f9e044b5119281edb5a4b0897f93b23b0bb6

### denoising_cnn

| Parallelism | Dual port | Pipeline | Run vectors (tests) | Execution cycles |
| ---: | --- | ---: | ---: | ---: |
| 1 | false | 0 | 1 | 564500 |
| 1 | true | 0 | 0 | skipped |
| 1 | false | 1 | 1 | 564500 |
| 1 | true | 1 | 0 | skipped |
| 2 | false | 0 | 1 | 315011 |
| 2 | true | 0 | 1 | 315009 |
| 2 | false | 1 | 1 | 316650 |
| 2 | true | 1 | 1 | 315797 |
| 4 | false | 0 | 1 | 186469 |
| 4 | true | 0 | 1 | 186465 |
| 4 | false | 1 | 1 | 187918 |
| 4 | true | 1 | 1 | 187914 |
| 8 | false | 0 | 1 | 124911 |
| 8 | true | 0 | 1 | 124903 |
| 8 | false | 1 | 1 | 130604 |
| 8 | true | 1 | 1 | 126953 |
| 16 | false | 0 | 1 | 123959 |
| 16 | true | 0 | 1 | 123959 |
| 16 | false | 1 | 1 | 130161 |
| 16 | true | 1 | 1 | 129935 |
| 32 | false | 0 | 1 | 123475 |
| 32 | true | 0 | 1 | 123483 |
| 32 | false | 1 | 1 | 125761 |
| 32 | true | 1 | 1 | 129377 |

### gan

| Parallelism | Dual port | Pipeline | Run vectors (tests) | Execution cycles |
| ---: | --- | ---: | ---: | ---: |
| 1 | false | 0 | 1 | 1348496 |
| 1 | true | 0 | 0 | skipped |
| 1 | false | 1 | 1 | 1348496 |
| 1 | true | 1 | 0 | skipped |
<<<<<<< HEAD
| 2 | false | 0 | 1 | 673064 |
| 2 | true | 0 | 1 | 673064 |
| 2 | false | 1 | 1 | 836712 |
| 2 | true | 1 | 1 | 673064 |
| 4 | false | 0 | 1 | 336560 |
| 4 | true | 0 | 1 | 336560 |
| 4 | false | 1 | 1 | 336568 |
| 4 | true | 1 | 1 | 336568 |
| 8 | false | 0 | 1 | 168308 |
| 8 | true | 0 | 1 | 168308 |
| 8 | false | 1 | 1 | 168320 |
| 8 | true | 1 | 1 | 168316 |
| 16 | false | 0 | 1 | 84182 |
| 16 | true | 0 | 1 | 84182 |
| 16 | false | 1 | 1 | 167412 |
| 16 | true | 1 | 1 | 146496 |
| 32 | false | 0 | 1 | 42834 |
| 32 | true | 0 | 1 | 42834 |
| 32 | false | 1 | 1 | 95812 |
| 32 | true | 1 | 1 | 95812 |
=======
| 2 | false | 0 | 1 | 1341144 |
| 2 | true | 0 | 1 | 1341144 |
| 2 | false | 1 | 1 | 1341152 |
| 2 | true | 1 | 1 | 1341144 |
| 4 | false | 0 | 1 | 670600 |
| 4 | true | 0 | 1 | 670600 |
| 4 | false | 1 | 1 | 670608 |
| 4 | true | 1 | 1 | 670608 |
| 8 | false | 0 | 1 | 335328 |
| 8 | true | 0 | 1 | 335328 |
| 8 | false | 1 | 1 | 335340 |
| 8 | true | 1 | 1 | 335336 |
| 16 | false | 0 | 1 | 167692 |
| 16 | true | 0 | 1 | 167692 |
| 16 | false | 1 | 1 | 167724 |
| 16 | true | 1 | 1 | 167720 |
| 32 | false | 0 | 1 | 85300 |
| 32 | true | 0 | 1 | 85300 |
| 32 | false | 1 | 1 | 95824 |
| 32 | true | 1 | 1 | 95824 |
>>>>>>> 0e59f9e044b5119281edb5a4b0897f93b23b0bb6

### housing_mlp

| Parallelism | Dual port | Pipeline | Run vectors (tests) | Execution cycles |
| ---: | --- | ---: | ---: | ---: |
<<<<<<< HEAD
| 1 | false | 0 | 1 | 991 |
| 1 | true | 0 | 0 | skipped |
| 1 | false | 1 | 1 | 991 |
| 1 | true | 1 | 0 | skipped |
| 2 | false | 0 | 1 | 516 |
| 2 | true | 0 | 1 | 516 |
| 2 | false | 1 | 1 | 568 |
| 2 | true | 1 | 1 | 516 |
| 4 | false | 0 | 1 | 288 |
| 4 | true | 0 | 1 | 288 |
| 4 | false | 1 | 1 | 294 |
| 4 | true | 1 | 1 | 294 |
| 8 | false | 0 | 1 | 174 |
| 8 | true | 0 | 1 | 174 |
| 8 | false | 1 | 1 | 183 |
| 8 | true | 1 | 1 | 180 |
| 16 | false | 0 | 1 | 117 |
| 16 | true | 0 | 1 | 117 |
| 16 | false | 1 | 1 | 173 |
| 16 | true | 1 | 1 | 157 |
| 32 | false | 0 | 1 | 106 |
| 32 | true | 0 | 1 | 106 |
| 32 | false | 1 | 1 | 160 |
| 32 | true | 1 | 1 | 174 |
=======
| 1 | false | 0 | 1 | 1680 |
| 1 | true | 0 | 0 | skipped |
| 1 | false | 1 | 1 | 1680 |
| 1 | true | 1 | 0 | skipped |
| 2 | false | 0 | 1 | 891 |
| 2 | true | 0 | 1 | 891 |
| 2 | false | 1 | 1 | 897 |
| 2 | true | 1 | 1 | 891 |
| 4 | false | 0 | 1 | 483 |
| 4 | true | 0 | 1 | 483 |
| 4 | false | 1 | 1 | 489 |
| 4 | true | 1 | 1 | 489 |
| 8 | false | 0 | 1 | 279 |
| 8 | true | 0 | 1 | 279 |
| 8 | false | 1 | 1 | 288 |
| 8 | true | 1 | 1 | 285 |
| 16 | false | 0 | 1 | 177 |
| 16 | true | 0 | 1 | 177 |
| 16 | false | 1 | 1 | 197 |
| 16 | true | 1 | 1 | 194 |
| 32 | false | 0 | 1 | 159 |
| 32 | true | 0 | 1 | 159 |
| 32 | false | 1 | 1 | 180 |
| 32 | true | 1 | 1 | 183 |
>>>>>>> 0e59f9e044b5119281edb5a4b0897f93b23b0bb6

### mlp

| Parallelism | Dual port | Pipeline | Run vectors (tests) | Execution cycles |
| ---: | --- | ---: | ---: | ---: |
<<<<<<< HEAD
| 1 | false | 0 | 1 | 244151 |
| 1 | true | 0 | 0 | skipped |
| 1 | false | 1 | 1 | 244151 |
| 1 | true | 1 | 0 | skipped |
| 2 | false | 0 | 1 | 121894 |
| 2 | true | 0 | 1 | 121894 |
| 2 | false | 1 | 1 | 151511 |
| 2 | true | 1 | 1 | 121894 |
| 4 | false | 0 | 1 | 61008 |
| 4 | true | 0 | 1 | 61008 |
| 4 | false | 1 | 1 | 61016 |
| 4 | true | 1 | 1 | 61016 |
| 8 | false | 0 | 1 | 30565 |
| 8 | true | 0 | 1 | 30565 |
| 8 | false | 1 | 1 | 30577 |
| 8 | true | 1 | 1 | 30573 |
| 16 | false | 0 | 1 | 15310 |
| 16 | true | 0 | 1 | 15310 |
| 16 | false | 1 | 1 | 30419 |
| 16 | true | 1 | 1 | 26627 |
| 32 | false | 0 | 1 | 7716 |
| 32 | true | 0 | 1 | 7716 |
| 32 | false | 1 | 1 | 17222 |
| 32 | true | 1 | 1 | 17222 |
=======
| 1 | false | 0 | 1 | 485543 |
| 1 | true | 0 | 0 | skipped |
| 1 | false | 1 | 1 | 485543 |
| 1 | true | 1 | 0 | skipped |
| 2 | false | 0 | 1 | 242817 |
| 2 | true | 0 | 1 | 242817 |
| 2 | false | 1 | 1 | 242825 |
| 2 | true | 1 | 1 | 242817 |
| 4 | false | 0 | 1 | 121501 |
| 4 | true | 0 | 1 | 121501 |
| 4 | false | 1 | 1 | 121509 |
| 4 | true | 1 | 1 | 121509 |
| 8 | false | 0 | 1 | 60843 |
| 8 | true | 0 | 1 | 60843 |
| 8 | false | 1 | 1 | 60855 |
| 8 | true | 1 | 1 | 60851 |
| 16 | false | 0 | 1 | 30449 |
| 16 | true | 0 | 1 | 30449 |
| 16 | false | 1 | 1 | 30481 |
| 16 | true | 1 | 1 | 30477 |
| 32 | false | 0 | 1 | 15317 |
| 32 | true | 0 | 1 | 15317 |
| 32 | false | 1 | 1 | 17234 |
| 32 | true | 1 | 1 | 17234 |
>>>>>>> 0e59f9e044b5119281edb5a4b0897f93b23b0bb6

### mnist

| Parallelism | Dual port | Pipeline | Run vectors (tests) | Execution cycles |
| ---: | --- | ---: | ---: | ---: |
<<<<<<< HEAD
| 1 | false | 0 | 1 | 4298589 |
| 1 | true | 0 | 0 | skipped |
| 1 | false | 1 | 1 | 4298589 |
| 1 | true | 1 | 0 | skipped |
| 2 | false | 0 | 1 | 2145594 |
| 2 | true | 0 | 1 | 2145590 |
| 2 | false | 1 | 1 | 2200564 |
| 2 | true | 1 | 1 | 2145593 |
| 4 | false | 0 | 1 | 1073306 |
| 4 | true | 0 | 1 | 1073302 |
| 4 | false | 1 | 1 | 1073613 |
| 4 | true | 1 | 1 | 1073385 |
| 8 | false | 0 | 1 | 537134 |
| 8 | true | 0 | 1 | 537130 |
| 8 | false | 1 | 1 | 570340 |
| 8 | true | 1 | 1 | 551173 |
| 16 | false | 0 | 1 | 279957 |
| 16 | true | 0 | 1 | 269006 |
| 16 | false | 1 | 1 | 331662 |
| 16 | true | 1 | 1 | 299551 |
| 32 | false | 0 | 1 | 140559 |
| 32 | true | 0 | 1 | 140489 |
| 32 | false | 1 | 1 | 170055 |
| 32 | true | 1 | 1 | 169985 |
=======
| 1 | false | 0 | 1 | 4701003 |
| 1 | true | 0 | 0 | skipped |
| 1 | false | 1 | 1 | 4701003 |
| 1 | true | 1 | 0 | skipped |
| 2 | false | 0 | 1 | 2346869 |
| 2 | true | 0 | 1 | 2346865 |
| 2 | false | 1 | 1 | 2351706 |
| 2 | true | 1 | 1 | 2346868 |
| 4 | false | 0 | 1 | 1174007 |
| 4 | true | 0 | 1 | 1174003 |
| 4 | false | 1 | 1 | 1174314 |
| 4 | true | 1 | 1 | 1174086 |
| 8 | false | 0 | 1 | 587548 |
| 8 | true | 0 | 1 | 587544 |
| 8 | false | 1 | 1 | 608196 |
| 8 | true | 1 | 1 | 589029 |
| 16 | false | 0 | 1 | 305164 |
| 16 | true | 0 | 1 | 294213 |
| 16 | false | 1 | 1 | 331682 |
| 16 | true | 1 | 1 | 305873 |
| 32 | false | 0 | 1 | 153226 |
| 32 | true | 0 | 1 | 153156 |
| 32 | false | 1 | 1 | 170061 |
| 32 | true | 1 | 1 | 169991 |
>>>>>>> 0e59f9e044b5119281edb5a4b0897f93b23b0bb6

### simple_mnist

| Parallelism | Dual port | Pipeline | Run vectors (tests) | Execution cycles |
| ---: | --- | ---: | ---: | ---: |
<<<<<<< HEAD
| 1 | false | 0 | 1 | 102802 |
| 1 | true | 0 | 0 | skipped |
| 1 | false | 1 | 1 | 102802 |
| 1 | true | 1 | 0 | skipped |
| 2 | false | 0 | 1 | 51480 |
| 2 | true | 0 | 1 | 51479 |
| 2 | false | 1 | 1 | 58243 |
| 2 | true | 1 | 1 | 51480 |
| 4 | false | 0 | 1 | 28621 |
| 4 | true | 0 | 1 | 28619 |
| 4 | false | 1 | 1 | 28681 |
| 4 | true | 1 | 1 | 28679 |
| 8 | false | 0 | 1 | 17892 |
| 8 | true | 0 | 1 | 17892 |
| 8 | false | 1 | 1 | 17929 |
| 8 | true | 1 | 1 | 17924 |
| 16 | false | 0 | 1 | 12423 |
| 16 | true | 0 | 1 | 12425 |
| 16 | false | 1 | 1 | 17952 |
| 16 | true | 1 | 1 | 16576 |
| 32 | false | 0 | 1 | 12394 |
| 32 | true | 0 | 1 | 12395 |
| 32 | false | 1 | 1 | 19302 |
| 32 | true | 1 | 1 | 19304 |
=======
| 1 | false | 0 | 1 | 156863 |
| 1 | true | 0 | 0 | skipped |
| 1 | false | 1 | 1 | 156863 |
| 1 | true | 1 | 0 | skipped |
| 2 | false | 0 | 1 | 78515 |
| 2 | true | 0 | 1 | 78514 |
| 2 | false | 1 | 1 | 78531 |
| 2 | true | 1 | 1 | 78515 |
| 4 | false | 0 | 1 | 44842 |
| 4 | true | 0 | 1 | 44840 |
| 4 | false | 1 | 1 | 44902 |
| 4 | true | 1 | 1 | 44900 |
| 8 | false | 0 | 1 | 28706 |
| 8 | true | 0 | 1 | 28706 |
| 8 | false | 1 | 1 | 28743 |
| 8 | true | 1 | 1 | 28738 |
| 16 | false | 0 | 1 | 17830 |
| 16 | true | 0 | 1 | 17832 |
| 16 | false | 1 | 1 | 17955 |
| 16 | true | 1 | 1 | 17930 |
| 32 | false | 0 | 1 | 17801 |
| 32 | true | 0 | 1 | 17802 |
| 32 | false | 1 | 1 | 19305 |
| 32 | true | 1 | 1 | 19307 |
>>>>>>> 0e59f9e044b5119281edb5a4b0897f93b23b0bb6

### small_resnet

| Parallelism | Dual port | Pipeline | Run vectors (tests) | Execution cycles |
| ---: | --- | ---: | ---: | ---: |
<<<<<<< HEAD
| 1 | false | 0 | 1 | 9398704 |
| 1 | true | 0 | 0 | skipped |
| 1 | false | 1 | 1 | 9398704 |
| 1 | true | 1 | 0 | skipped |
| 2 | false | 0 | 1 | 4704411 |
| 2 | true | 0 | 1 | 4704405 |
| 2 | false | 1 | 1 | 4712512 |
| 2 | true | 1 | 1 | 4704422 |
| 4 | false | 0 | 1 | 2354881 |
| 4 | true | 0 | 1 | 2354869 |
| 4 | false | 1 | 1 | 2355716 |
| 4 | true | 1 | 1 | 2355704 |
| 8 | false | 0 | 1 | 1180346 |
| 8 | true | 0 | 1 | 1180334 |
| 8 | false | 1 | 1 | 1190194 |
| 8 | true | 1 | 1 | 1180841 |
| 16 | false | 0 | 1 | 600342 |
| 16 | true | 0 | 1 | 595831 |
| 16 | false | 1 | 1 | 620912 |
| 16 | true | 1 | 1 | 606559 |
| 32 | false | 0 | 1 | 420144 |
| 32 | true | 0 | 1 | 424681 |
| 32 | false | 1 | 1 | 433982 |
| 32 | true | 1 | 1 | 446558 |
=======
| 1 | false | 0 | 1 | 9430045 |
| 1 | true | 0 | 0 | skipped |
| 1 | false | 1 | 1 | 9430045 |
| 1 | true | 1 | 0 | skipped |
| 2 | false | 0 | 1 | 4720086 |
| 2 | true | 0 | 1 | 4720080 |
| 2 | false | 1 | 1 | 4724280 |
| 2 | true | 1 | 1 | 4720097 |
| 4 | false | 0 | 1 | 2364286 |
| 4 | true | 0 | 1 | 2364274 |
| 4 | false | 1 | 1 | 2365121 |
| 4 | true | 1 | 1 | 2365109 |
| 8 | false | 0 | 1 | 1186616 |
| 8 | true | 0 | 1 | 1186604 |
| 8 | false | 1 | 1 | 1196464 |
| 8 | true | 1 | 1 | 1187111 |
| 16 | false | 0 | 1 | 603477 |
| 16 | true | 0 | 1 | 598966 |
| 16 | false | 1 | 1 | 620915 |
| 16 | true | 1 | 1 | 607345 |
| 32 | false | 0 | 1 | 423279 |
| 32 | true | 0 | 1 | 427816 |
| 32 | false | 1 | 1 | 433985 |
| 32 | true | 1 | 1 | 446561 |
>>>>>>> 0e59f9e044b5119281edb5a4b0897f93b23b0bb6

### sms_cnn

| Parallelism | Dual port | Pipeline | Run vectors (tests) | Execution cycles |
| ---: | --- | ---: | ---: | ---: |
| 1 | false | 0 | 1 | 856347 |
| 1 | true | 0 | 0 | skipped |
| 1 | false | 1 | 1 | 856347 |
| 1 | true | 1 | 0 | skipped |
| 2 | false | 0 | 1 | 438818 |
| 2 | true | 0 | 1 | 438814 |
| 2 | false | 1 | 1 | 441629 |
| 2 | true | 1 | 1 | 438818 |
| 4 | false | 0 | 1 | 220102 |
| 4 | true | 0 | 1 | 220098 |
| 4 | false | 1 | 1 | 221434 |
| 4 | true | 1 | 1 | 221430 |
| 8 | false | 0 | 1 | 110909 |
| 8 | true | 0 | 1 | 110901 |
| 8 | false | 1 | 1 | 112581 |
| 8 | true | 1 | 1 | 112554 |
| 16 | false | 0 | 1 | 107516 |
| 16 | true | 0 | 1 | 107508 |
| 16 | false | 1 | 1 | 110275 |
| 16 | true | 1 | 1 | 109334 |
| 32 | false | 0 | 1 | 106732 |
| 32 | true | 0 | 1 | 106740 |
| 32 | false | 1 | 1 | 108718 |
| 32 | true | 1 | 1 | 109129 |
